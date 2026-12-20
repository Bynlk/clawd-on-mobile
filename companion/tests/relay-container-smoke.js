"use strict";

const assert = require("node:assert/strict");
const { execFileSync, spawnSync } = require("node:child_process");
const { randomBytes } = require("node:crypto");
const { once } = require("node:events");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { setTimeout: delay } = require("node:timers/promises");
const { connectRelay } = require("../relay/client");
const { exportServer } = require("../relay/container");
const { readRelayConfig } = require("../relay/self-host");
const { protect, revoke } = require("../relay/revocations");
const { host, digest } = require("../relay/server");
const { relayCertificate } = require("./relay-certificate");

const docker = (...args) => execFileSync("docker", args, { encoding: "utf8", timeout: 30000 }).trim();
const inspect = (id, template) => docker("inspect", "--format", template, id);
const random = size => randomBytes(size).toString("hex");

async function waitForHealth(id) {
  for (let i = 0; i < 225; i++) {
    const status = inspect(id, "{{.State.Health.Status}}");
    if (status === "healthy") return;
    if (status === "unhealthy" || inspect(id, "{{.State.Running}}") !== "true") break;
    await delay(200);
  }
  const state = JSON.parse(inspect(id, "{{json .State}}"));
  console.error(state.Status, state.ExitCode, state.Health?.Status);
  throw Error("Relay did not become healthy");
}

async function run() {
  assert.equal(process.argv[2], "--isolated-engine");
  assert.equal(process.platform, "linux");
  assert.ok(process.env.DOCKER_HOST?.startsWith("unix:///"));
  assert.ok(!process.env.DOCKER_CONTEXT);
  assert.equal(process.getuid(), 1000);
  const useCompose = process.argv[3] === "--compose";
  const project = "relay-smoke";
  if (useCompose) {
    assert.equal(docker("ps", "--all", "--quiet", "--filter", "label=com.docker.compose.project=" + project), "");
    assert.equal(docker("network", "ls", "--quiet", "--filter", "label=com.docker.compose.project=" + project), "");
  }
  const offer = random(32), dial = random(32), route = random(16);
  const { key, cert } = relayCertificate();
  const temp = fs.mkdtempSync(path.join(os.tmpdir(), "relay-container-"));
  const file = name => path.join(temp, name);
  const compose = (...args) => execFileSync("docker", [
    "compose", "--project-name", project, "--file",
    path.resolve(__dirname, "../relay/compose.yaml"), ...args,
  ], {
    encoding: "utf8", timeout: 30000,
    env: { ...process.env, RELAY_BIND: host, RELAY_PORT: "0",
      RELAY_CONFIG: file("export"), RELAY_REVOCATIONS: file("protected/revocations") },
  }).trim();
  let id;
  try {
    fs.writeFileSync(file("tls.key"), key, { mode: 0o600 });
    fs.writeFileSync(file("tls.pem"), cert);
    const config = { version: 1, listen: { host, port: 8443 }, tls: { keyFile: "tls.key", certFile: "tls.pem" },
      routes: [{ id: route, offerDigest: digest(offer).toString("hex"), dialDigest: digest(dial).toString("hex") }] };
    protect(config, temp, file("protected"));
    const server = file("protected/server.json");
    const ledger = file("protected/revocations");
    exportServer(server, file("export"));
    if (useCompose) {
      compose("up", "--detach", "--no-build", "--pull", "never");
      id = compose("ps", "--quiet", "relay");
    } else {
      id = docker("run", "--detach", "--pull=never", "--read-only", "--cap-drop=ALL", "--pids-limit=64",
        "--security-opt=no-new-privileges:true", "--health-interval=1s", "-p", host + "::8443",
        "--mount", "type=bind,source=" + file("export") + ",target=/config,readonly",
        "--mount", "type=bind,source=" + ledger + ",target=/revocations,readonly", "isolated-relay");
    }
    assert.match(id, /^[a-f0-9]{64}$/);
    const endpoint = () => {
      const published = docker("port", id, "8443/tcp");
      assert.match(published, /^127\.0\.0\.1:\d+$/);
      return { route, ca: cert, port: Number(published.split(":")[1]), timeoutMs: 3000 };
    };
    await waitForHealth(id);
    assert.equal(inspect(id, "{{.Config.User}}"), "1000:1000");
    assert.equal(inspect(id, "{{.HostConfig.ReadonlyRootfs}}"), "true");
    assert.deepEqual(JSON.parse(inspect(id, "{{json .Mounts}}"))
      .map(({ Destination, RW }) => [Destination, RW]).sort(), [["/config", false], ["/revocations", false]]);
    assert.deepEqual(JSON.parse(inspect(id, "{{json .HostConfig.CapDrop}}")), ["ALL"]);
    assert.equal(inspect(id, "{{.HostConfig.PidsLimit}}"), "64");
    assert.ok(JSON.parse(inspect(id, "{{json .HostConfig.SecurityOpt}}"))
      .some(option => /^no-new-privileges[:=]true$/.test(option)));
    const [a, b] = await Promise.all([connectRelay({ ...endpoint(), role: "offer", secret: offer }),
      connectRelay({ ...endpoint(), role: "dial", secret: dial })]);
    for (const [from, to] of [[a,b],[b,a]]) {
      const message = randomBytes(64);
      const read = once(to, "data", { signal: AbortSignal.timeout(3000) });
      from.write(message);
      assert.deepEqual((await read)[0], message);
    }
    const closed = Promise.all([a,b].map(socket => once(socket, "close", { signal: AbortSignal.timeout(6000) })));
    revoke(readRelayConfig(server), route);
    await closed;
    const rejected = () => assert.rejects(connectRelay({ ...endpoint(), role: "dial", secret: dial }), /403/);
    await rejected();
    docker("restart", id);
    await waitForHealth(id);
    await rejected();
    const fault = path.join(ledger, "malformed");
    fs.writeFileSync(fault, "invalid");
    assert.equal(docker("wait", id), "1");
    fs.unlinkSync(fault);
    docker("start", id);
    await waitForHealth(id);
    await rejected();
    docker("stop", id);
    assert.equal(inspect(id, "{{.State.ExitCode}}"), "0");
    const logs = spawnSync("docker", ["logs", id], { encoding: "utf8", timeout: 10000 });
    assert.equal(logs.status, 0);
    for (const secret of [offer, dial, route, "PRIVATE KEY"]) {
      assert.ok(!logs.stdout.includes(secret) && !logs.stderr.includes(secret));
    }
    assert.equal(logs.stdout.trim().split("\n").filter(line => line === "Relay listening").length, 3);
    assert.equal(logs.stderr.trim(), "Relay error: revocation state");
    console.log(`Docker ${useCompose ? "Compose " : ""}relay passed: health, read-only mounts, TLS, revocation, restart, fault and recovery`);
  } finally {
    try {
      if (useCompose) {
        compose("down");
        assert.equal(compose("ps", "--all", "--quiet"), "");
      }
      else if (id && /^[a-f0-9]{64}$/.test(id)) docker("rm", "--force", id);
    } finally {
      fs.rmSync(temp, { recursive: true, force: true });
    }
  }
}

run().catch(error => { console.error(error.message); process.exitCode = 1; });
