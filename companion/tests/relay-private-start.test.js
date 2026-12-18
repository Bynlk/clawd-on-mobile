"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { X509Certificate } = require("node:crypto");
const { once } = require("node:events");
const fs = require("node:fs");
const net = require("node:net");
const os = require("node:os");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const { relayFromConfig } = require("../relay/self-host");
const { connectRelay } = require("../relay/client");
const { readDesktopRelay } = require("../relay/desktop-config");
const { digest, host } = require("../relay/server");
const { startPrivate } = require("../relay/private-start");

const pin = "c".repeat(64);

function directory(t) {
  const base = fs.mkdtempSync(path.join(os.tmpdir(), "companion-private-"));
  t.after(() => fs.rmSync(base, { recursive: true, force: true }));
  return path.join(base, "configuration");
}

async function bind(port = 0) {
  const listener = net.createServer().listen(port, host);
  await once(listener, "listening");
  return listener;
}

async function unusedPort() {
  const listener = await bind();
  const port = listener.address().port;
  await new Promise(resolve => listener.close(resolve));
  return port;
}

test("explicit local address and unique output directory are required", async t => {
  const dir = directory(t);
  for (const address of ["0.0.0.0", "127.1", "localhost", "192.0.2.1", "8.8.8.8", "::"]) {
    await assert.rejects(startPrivate(address, 8443, pin, dir), /address/);
  }
  for (const port of [0, 1.1, 65536, NaN, "8443"]) {
    await assert.rejects(startPrivate(host, port, pin, dir), /port/);
  }
  await assert.rejects(startPrivate(host, 8443, pin.slice(1), dir), /fingerprint/);
  assert.equal(fs.existsSync(dir), false);
  fs.mkdirSync(dir);
  fs.writeFileSync(path.join(dir, "server.json"), "existing");
  const port = await unusedPort();
  await assert.rejects(startPrivate(host, port, pin, dir), /directory/);
  const released = await bind(port);
  released.close();
  assert.deepEqual(fs.readdirSync(dir), ["server.json"]);
  assert.equal(fs.readFileSync(path.join(dir, "server.json"), "utf8"), "existing");
});

test("an occupied port fails cleanly without replacing the listener or exposing arguments", async t => {
  const dir = directory(t);
  const busy = await bind();
  t.after(() => busy.close());
  const result = spawnSync(process.execPath, [require.resolve("../relay/private-start"), host,
    String(busy.address().port), pin, dir], { encoding: "utf8", timeout: 10000 });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /port in use/);
  assert.ok(!result.stderr.includes(pin) && !result.stderr.includes(dir) && !result.stdout);
  assert.ok(busy.listening);
  assert.equal(fs.existsSync(dir), false);
});

test("private starter proves a matching TLS endpoint, retains separate roles and restarts from disk", async t => {
  const dir = directory(t);
  const port = await unusedPort();
  const file = name => path.join(dir, name);
  const json = name => JSON.parse(fs.readFileSync(file(name), "utf8"));
  const started = await startPrivate(host, port, pin, dir);
  try {
    assert.equal(started.port, port);
    assert.ok(started.expires > Date.now());
    const server = json("server.json");
    const desktop = readDesktopRelay(file("desktop.json"));
    const android = json("android.json");
    assert.equal(android.desktopPin, pin);
    assert.equal(android.host, host);
    assert.equal(android.port, port);
    assert.notEqual(android.dialSecret, desktop.secret);
    assert.equal(android.fingerprint, desktop.fingerprint);
    assert.equal(started.fingerprint, desktop.fingerprint);
    const cert = new X509Certificate(desktop.ca);
    assert.equal(cert.checkIP(host), host);
    assert.equal(cert.checkIP("192.0.2.1"), undefined);
    assert.equal(cert.fingerprint256.replaceAll(":", "").toLowerCase(), desktop.fingerprint);
    assert.deepEqual(server.routes, [{ id: android.route, dialDigest: digest(android.dialSecret).toString("hex"),
      offerDigest: digest(desktop.secret).toString("hex") }]);
    assert.ok(!JSON.stringify(server).includes(android.dialSecret));
    assert.ok(!JSON.stringify(server).includes(desktop.secret));
    assert.ok(!desktop.ca.includes("PRIVATE KEY"));
    if (process.platform !== "win32") {
      for (const name of fs.readdirSync(dir)) assert.equal(fs.statSync(file(name)).mode & 0o077, 0);
    }
  } finally {
    await started.relay.close();
  }
  const relay = relayFromConfig(file("server.json"));
  await relay.listen();
  try {
    const desktop = readDesktopRelay(file("desktop.json"));
    const android = json("android.json");
    const [a, b] = await Promise.all([
      connectRelay({ ...desktop, role: "offer" }),
      connectRelay({ ...desktop, role: "dial", secret: android.dialSecret }),
    ]);
    const received = once(b, "data");
    a.write("restarted");
    assert.equal((await received)[0].toString(), "restarted");
    a.destroy();
    b.destroy();
  } finally {
    await relay.close();
  }
});
