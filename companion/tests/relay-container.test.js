"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const { digest, host } = require("../relay/server");
const { protect, revoke } = require("../relay/revocations");
const { readRelayConfig, prepareRelay } = require("../relay/self-host");
const { relayCertificate } = require("./relay-certificate");
const { exportServer, checkHealth } = require("../relay/container");

const dir = path.resolve(__dirname, "../relay");

test("container export excludes endpoint files, uses the live ledger and never overwrites", async t => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-container-"));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const file = name => path.join(root, name);
  const tls = relayCertificate();
  fs.writeFileSync(file("source.key"), tls.key);
  fs.writeFileSync(file("source.crt"), tls.cert + "\nextra metadata\n");
  const route = { id: "a".repeat(32), offerDigest: digest("b".repeat(64)).toString("hex"),
    dialDigest: digest("c".repeat(64)).toString("hex") };
  const original = { version: 1, listen: { host, port: 8765 }, tls: { keyFile: "source.key", certFile: "source.crt" }, routes: [route] };
  fs.writeFileSync(file("server.json"), JSON.stringify(original));
  fs.writeFileSync(file("desktop.json"), "must not enter the image");
  assert.throws(() => exportServer(file("server.json"), file("out")), /protected/);
  protect(original, root, file("protected"));
  const source = file("protected/server.json");
  exportServer(source, file("out"));
  assert.throws(() => exportServer(source, file("out")), /directory/);
  assert.deepEqual(fs.readdirSync(file("out")).sort(), ["relay.key", "relay.pem", "server.json"]);
  assert.doesNotMatch(fs.readFileSync(file("out/relay.pem"), "utf8"), /extra metadata/);
  assert.equal(fs.readFileSync(file("out/server.json"), "utf8").includes(root), false);
  const config = readRelayConfig(file("out/server.json"));
  assert.deepEqual(config.listen, { host: "0.0.0.0", port: 8443 });
  assert.equal(config.revocations.directory, "/revocations");
  const protectedConfig = readRelayConfig(source);
  assert.equal(config.revocations.identity, protectedConfig.revocations.identity);
  config.revocations.directory = protectedConfig.revocations.directory;
  config.listen = { host, port: 0 };
  const { relay, leaf } = prepareRelay(config, file("out"));
  const port = await relay.listen();
  try {
    await checkHealth(port, leaf);
    await assert.rejects(checkHealth(port, new (require("node:crypto").X509Certificate)(relayCertificate().cert)));
    revoke(protectedConfig, route.id);
    assert.throws(() => exportServer(source, file("after")), /active/);
    assert.equal(fs.existsSync(file("after")), false);
  } finally { await relay.close(); }
  await assert.rejects(checkHealth(port, leaf));
});

test("Docker build includes only server files and uses a pinned non-root runtime", () => {
  const read = name => fs.readFileSync(path.join(dir, name), "utf8").replaceAll("\r", "");
  const recipe = read("Dockerfile");
  assert.match(recipe, /^FROM node:[^\s]+@sha256:[0-9a-f]{64}$/m);
  assert.match(recipe, /^USER 1000:1000$/m);
  assert.match(recipe, /^HEALTHCHECK /m);
  const files = ["container.js", "files.js", "revocations.js", "self-host.js", "server.js"];
  assert.deepEqual(read(".dockerignore").trim().split("\n"), ["*", ...files.map(name => "!" + name)]);
  assert.deepEqual(recipe.split("\n").filter(line => line.startsWith("COPY ")), ["COPY " + files.join(" ") + " ./"]);
  const yaml = read("compose.yaml");
  assert.ok(yaml.includes("127.0.0.1") && yaml.includes("cap_drop: [ALL]") && yaml.includes("no-new-privileges:true"));
  assert.equal(yaml.match(/read_only: true/g)?.length, 3);
  assert.equal(yaml.match(/create_host_path: false/g)?.length, 2);
  assert.doesNotMatch(yaml, /privileged:|network_mode:|docker.sock/);
  const missing = spawnSync(process.execPath, [path.join(dir, "container.js"), "health"], { encoding: "utf8" });
  assert.equal(missing.status, 1);
  assert.equal(missing.stderr.trim(), "Relay health check failed");
});
