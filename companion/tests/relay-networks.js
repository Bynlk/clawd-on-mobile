"use strict";

// Run with Linux Node. Everything below the launcher lives inside a fresh
// unprivileged user namespace and its own network namespaces.
const assert = require("node:assert/strict");
const { spawn, execFileSync } = require("node:child_process");
const { createHash, randomBytes } = require("node:crypto");
const { once } = require("node:events");
const fs = require("node:fs");
const net = require("node:net");
const os = require("node:os");
const path = require("node:path");
const tls = require("node:tls");
const { setTimeout: delay } = require("node:timers/promises");
const { createLan } = require("../plugins/android/lan");
const { startPrivate } = require("../relay/private-start");
const { relayFromConfig } = require("../relay/self-host");
const { readDesktopRelay } = require("../relay/desktop-config");
const { offerSummaries } = require("../relay/desktop");
const { connectRelay } = require("../relay/client");

const ip = (...args) => execFileSync("ip", args, { encoding: "utf8" });
const links = () => JSON.parse(ip("-j", "link")).map(link => link.ifname);
const address = "10.240.99.1";
const port = 48499;
const random = n => randomBytes(n).toString("hex");
const subnet = index => "10.240." + index + ".";
const summary = { id: "synthetic-one", title: "Network fixture", project: "Isolated", agent: "Codex", updatedAtMillis: 1 };

async function request(options, pin, message) {
  const socket = tls.connect({ ...options, rejectUnauthorized: false });
  try {
    socket.setTimeout(3000, () => socket.destroy(Error("Request timeout")));
    await once(socket, "secureConnect");
    const actual = createHash("sha256").update(socket.getPeerCertificate().raw).digest("hex");
    if (actual !== pin) throw Error("Desktop certificate changed");
    socket.write(JSON.stringify(message) + "\n");
    let line = "";
    for await (const data of socket) line += data;
    return JSON.parse(line);
  } finally {
    socket.destroy();
    options.socket?.destroy();
  }
}

function createPeer(index) {
  const child = spawn("unshare", ["--net", process.execPath, __filename, "peer", String(index)],
    { stdio: ["ignore", "inherit", "inherit", "ipc"] });
  const exit = once(child, "exit");
  async function receive() {
    const [result] = await once(child, "message", { signal: AbortSignal.timeout(10000) });
    if (result.fixtureFailure) throw Error(result.fixtureFailure);
    return result;
  }
  const ready = receive();
  return {
    async setup() {
      await ready;
      const name = "side" + index;
      ip("link", "add", name, "type", "veth", "peer", "name", "client" + index);
      ip("link", "set", "client" + index, "netns", String(child.pid));
      ip("address", "add", subnet(index) + "1/24", "dev", name);
      ip("link", "set", name, "up");
      await this.call("configure");
    },
    async call(op, data) {
      const result = receive();
      child.send({ op, data });
      return result;
    },
    async close() {
      if (child.connected) child.disconnect();
      const timeout = setTimeout(() => child.kill(), 2000);
      try { await exit; } finally { clearTimeout(timeout); }
    },
  };
}

async function peer(index) {
  assert.deepEqual(links(), ["lo"]);
  const local = subnet(index) + "2";
  const other = subnet(3 - index) + "2";
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-net-peer-"));
  let lan, accept, stop, id, phone;
  let operation, chatEpoch;
  const calls = [];
  process.once("disconnect", async () => {
    stop?.();
    accept?.close();
    await lan?.stop();
    fs.rmSync(root, { recursive: true, force: true });
  });
  async function handle({ op, data }) {
    if (op === "configure") {
      const name = "client" + index;
      ip("link", "set", "lo", "up");
      ip("address", "add", local + "/24", "dev", name);
      ip("link", "set", name, "up");
      ip("route", "add", address + "/32", "via", subnet(index) + "1");
      assert.equal(ip("route", "show", "default").trim(), "");
      const socket = net.connect({ host: other, port: 39847 });
      try {
        const [error] = await once(socket, "error", { signal: AbortSignal.timeout(2000) });
        assert.equal(error.code, "ENETUNREACH");
      } finally { socket.destroy(); }
      return {};
    }
    if (index === 1) {
      if (op === "pair") {
        lan = createLan({ dir: root, allowLoopback: true, requestChat: async command => {
          calls.push(command.op);
          assert.equal(command.relay, true);
          assert.equal(command.sessionId, summary.id);
          assert.equal(command.relayEpoch, chatEpoch);
          if (command.op === "send") {
            assert.equal(command.text, "network fixture");
            operation = command.operationId;
            return { ok: true, status: "unknown" };
          }
          assert.equal(command.operationId, operation);
          return { ok: true, status: "queued" };
        } });
        const desktop = await lan.start("127.0.0.1", 39847);
        const key = random(32);
        const invitation = await lan.invite();
        const { token } = JSON.parse(invitation.invite.text);
        const response = await request({ host: "127.0.0.1", port: desktop.port }, desktop.pin,
          { v: 1, op: "pair", key, name: "Phone", token });
        assert.ok(response.ok);
        await lan.stop();
        const moved = await lan.start(local, 39847);
        assert.equal(moved.pin, desktop.pin);
        id = lan.snapshot().devices[0].id;
        lan.setSessions([summary]);
        return { key, pin: desktop.pin };
      }
      if (op === "offer") {
        accept = lan.relayAcceptor(false, true, true);
        stop = offerSummaries(data, accept);
      } else if (op === "write") {
        const [device] = lan.snapshot().devices;
        chatEpoch = random(16);
        lan.shareRelayHistory(id, summary.id, data, device.relayLease, "write", chatEpoch);
      } else if (op === "calls") return { calls };
      else if (op === "grant") lan.grant(id, data);
      else if (op === "revoke") lan.revoke(id);
      else throw Error("Invalid desktop operation");
      return {};
    }
    if (op === "import") { phone = data; return {}; }
    const open = () => connectRelay({ ...phone.endpoint, role: "dial", timeoutMs: 1800,
      fingerprint: op === "outer" ? "0".repeat(64) : phone.endpoint.fingerprint });
    if (op === "outer") { await assert.rejects(open(), /certificate changed/); return {}; }
    if (op === "down") { await assert.rejects(open(), /ECONNREFUSED/); return {}; }
    if (op === "visit" || op === "submit") {
      const response = await request({ socket: await open() }, phone.pin, { v: 1, op: "syncInteractive", key: phone.key });
      if (op === "visit") return response;
      chatEpoch = response.sessions[0].chatEpoch;
      assert.equal(response.sessions[0].chat, "write");
      operation = random(16);
    }
    if (["submit", "check", "stale"].includes(op)) {
      return request({ socket: await open() }, phone.pin, { v: 1, key: phone.key,
        sessionId: summary.id, operationId: operation, chatEpoch,
        ...(op === "check" ? { op: "result" } : { op: "send", text: "network fixture" }) });
    }
    const read = async () => request({ socket: await open() }, op === "inner" ? "0".repeat(64) : phone.pin,
      { v: 1, op: "sync", key: op === "wrong" ? random(32) : phone.key });
    if (op === "inner") { await assert.rejects(read(), /Desktop certificate changed/); return {}; }
    if (op === "recover") {
      for (let index = 0; index < 16; index++) {
        try { return await read(); }
        catch (error) { if (!error.message.includes("(503)")) throw error; }
        await delay(150);
      }
      throw Error("No recovered offer");
    }
    return read();
  }
  process.on("message", input => handle(input).then(result => process.send(result),
    error => process.send({ fixtureFailure: input.op + ": " + (error.code ?? error.message) })));
  process.send({ ready: true });
}

async function middle() {
  assert.deepEqual(links(), ["lo"]);
  assert.match(process.argv[3] ?? "", /^net:\[\d+\]$/);
  assert.notEqual(fs.readlinkSync("/proc/self/ns/net"), process.argv[3]);
  ip("link", "set", "lo", "up");
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-net-relay-"));
  const target = path.join(dir, "relay");
  const desktop = createPeer(1), mobile = createPeer(2);
  let relay;
  try {
    await desktop.setup();
    await mobile.setup();
    console.log("Two isolated networks verified: no direct path and no default route");
    ip("addr", "add", address + "/32", "dev", "side1");
    const { key, pin } = await desktop.call("pair");
    ({ relay } = await startPrivate(address, port, pin, target));
    const endpoint = readDesktopRelay(path.join(target, "desktop.json"));
    const phone = JSON.parse(fs.readFileSync(path.join(target, "android.json")));
    await desktop.call("offer", endpoint);
    await mobile.call("import", { key, pin, endpoint: { ...endpoint, secret: phone.dialSecret } });
    await mobile.call("outer");
    await mobile.call("inner");
    assert.equal((await mobile.call("wrong")).error, "revoked");
    assert.deepEqual((await mobile.call("sync")).sessions, []);
    await desktop.call("grant", true);
    assert.deepEqual((await mobile.call("sync")).sessions, [summary]);
    console.log("Both TLS pins, phone identity and authorized summary verified");
    await relay.close();
    await mobile.call("down");
    relay = relayFromConfig(path.join(target, "server.json"));
    await relay.listen();
    assert.deepEqual((await mobile.call("recover")).sessions, [summary]);
    await mobile.call("visit");
    await desktop.call("write", true);
    assert.equal((await mobile.call("submit")).status, "unknown");
    assert.equal((await mobile.call("check")).status, "queued");
    await desktop.call("write", false);
    assert.equal((await mobile.call("stale")).error, "denied");
    assert.deepEqual((await desktop.call("calls")).calls, ["send", "result"]);
    console.log("One synthetic submission, one original receipt query and stale grant rejection verified");
    await desktop.call("grant", false);
    assert.equal((await mobile.call("sync")).allowed, false);
    await desktop.call("revoke");
    assert.equal((await mobile.call("sync")).error, "revoked");
    console.log("Relay outage, restart, withdrawal and pairing revocation verified");
  } finally {
    await desktop.close();
    await mobile.close();
    await relay?.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

async function main() {
  if (process.platform !== "linux") throw Error("Run under Linux with unshare and iproute2");
  if (process.argv[2] === "middle") return middle();
  if (process.argv[2] === "peer") return peer(Number(process.argv[3]));
  execFileSync("unshare", ["--user", "--map-root-user", "--net", process.execPath, __filename, "middle",
    fs.readlinkSync("/proc/self/ns/net")],
    { stdio: "inherit", timeout: 45000 });
}

main().catch(error => { console.error(error); process.exitCode = 1; });
