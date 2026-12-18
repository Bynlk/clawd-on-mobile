"use strict";

const assert = require("node:assert/strict");
const { randomBytes } = require("node:crypto");
const { once } = require("node:events");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { spawn, spawnSync } = require("node:child_process");
const test = require("node:test");
const { setTimeout: delay } = require("node:timers/promises");
const { createRelay, digest, host } = require("../relay/server");
const { connectRelay } = require("../relay/client");
const { relayFromConfig } = require("../relay/self-host");
const { readDesktopRelay } = require("../relay/desktop-config");
const { relayCertificate } = require("./relay-certificate");

const { key, cert } = relayCertificate();
const script = path.join(__dirname, "../relay/self-host.js");

function route() {
  const id = randomBytes(16).toString("hex");
  const offer = randomBytes(32).toString("hex");
  const dial = randomBytes(32).toString("hex");
  const row = { id, offerDigest: digest(offer).toString("hex"), dialDigest: digest(dial).toString("hex") };
  return { row, offer, dial };
}

async function configuration(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-relay-config-"));
  t.after(() => {
    for (const file of ["tls.key", "tls.crt", "relay.json", "desktop.json"]) fs.rmSync(path.join(dir, file), { force: true });
    fs.rmdirSync(dir);
  });
  const reservation = createRelay({ key, cert });
  const port = await reservation.listen();
  await reservation.close();
  fs.writeFileSync(path.join(dir, "tls.key"), key);
  fs.writeFileSync(path.join(dir, "tls.crt"), cert);
  const file = path.join(dir, "relay.json");
  const a = route();
  const b = route();
  const config = { version: 1, listen: { host, port }, tls: { keyFile: "tls.key", certFile: "tls.crt" },
    routes: [a.row, b.row] };
  const write = value => fs.writeFileSync(file, JSON.stringify(value));
  write(config);
  return { dir, file, config, write, a, b, port };
}

function run(command, file) {
  const result = spawnSync(process.execPath, [script, command, file], { encoding: "utf8", timeout: 5000, windowsHide: true });
  assert.ifError(result.error);
  return result;
}

function connect(port, route, role) {
  return connectRelay({ port, ca: cert, route: route.row.id, role, secret: route[role], timeoutMs: 1200 });
}

async function channel(port, route) {
  const offer = connect(port, route, "offer");
  const dial = (async () => {
    for (let attempt = 0; attempt < 20; attempt++) {
      try { return await connect(port, route, "dial"); }
      catch (error) {
        if (!error.message.includes("(503)")) throw error;
        await delay(15);
      }
    }
    throw new Error("No offer");
  })();
  return Promise.all([offer, dial]);
}

test("preflight validates TLS, explicit listener and scoped credentials without binding or logging them", async t => {
  const { file, config, write, a, port, dir } = await configuration(t);
  const valid = run("check", file);
  assert.equal(valid.status, 0);
  assert.equal(valid.stdout.trim(), "Relay configuration valid");
  await assert.rejects(connect(port, a, "dial"), /ECONNREFUSED/);
  assert.throws(() => relayFromConfig(file, Date.now() + 172_800_000), /TLS date/);
  for (const invalid of [
    { ...config, version: 2 }, { ...config, listen: { host: "localhost", port } },
    { ...config, listen: { host, port: 0 } },
    { ...config, tls: { ...config.tls, keyFile: "missing.pem" } },
    { ...config, routes: [{ ...a.row, secret: a.dial }] },
    { ...config, routes: [a.row, a.row] },
    { ...config, routes: [a.row, { ...config.routes[1], dialDigest: a.row.offerDigest }] },
  ]) {
    write(invalid);
    const result = run("serve", file);
    assert.equal(result.status, 1);
    assert.equal(result.stdout, "");
    assert.match(result.stderr.trim(), /^Relay error: [a-zA-Z ]+$/);
    for (const secret of [dir, a.row.id, a.dial, a.row.offerDigest]) assert.ok(!result.stderr.includes(secret));
    await assert.rejects(connect(port, a, "dial"), /ECONNREFUSED/);
  }
  write(config);
  fs.writeFileSync(path.join(dir, "tls.key"), relayCertificate().key);
  assert.throws(() => relayFromConfig(file), /TLS certificate or private key/);
});

test("restarting with the updated route file disconnects old sockets and rejects removed credentials", async t => {
  const { file, config, write, port, a, b } = await configuration(t);
  const first = relayFromConfig(file);
  t.after(() => first.close());
  assert.equal(await first.listen(), port);
  const [offer, dial] = await channel(port, a);
  const incoming = once(offer, "data");
  dial.write(Buffer.from([0x17, 0x03, 0x03, 0x00, 0x01, 0xa5]));
  assert.deepEqual((await incoming)[0], Buffer.from([0x17, 0x03, 0x03, 0x00, 0x01, 0xa5]));
  const disconnected = [once(offer, "close"), once(dial, "close")];
  write({ ...config, routes: [b.row] });
  await first.close();
  await Promise.all(disconnected);

  const second = relayFromConfig(file);
  t.after(() => second.close());
  await second.listen();
  for (const role of ["offer", "dial"]) await assert.rejects(connect(port, a, role), /403/);
  const [nextOffer, nextDial] = await channel(port, b);
  const next = once(nextDial, "data");
  nextOffer.write("synthetic next route");
  assert.equal((await next)[0].toString(), "synthetic next route");
});

test("the standalone serve command starts an actual TLS listener", { timeout: 5000 }, async t => {
  const { file, port, a } = await configuration(t);
  const child = spawn(process.execPath, [script, "serve", file], { windowsHide: true });
  const exit = once(child, "exit");
  t.after(async () => {
    child.kill();
    await exit;
  });
  const stderr = [];
  child.stderr.on("data", bytes => stderr.push(bytes));
  const started = once(child.stdout, "data").then(([bytes]) => bytes.toString().trim());
  assert.equal(await Promise.race([started, exit.then(() => "early exit")]), "Relay listening");
  const [offer, dial] = await channel(port, a);
  const incoming = once(offer, "data");
  dial.write("synthetic tunnel");
  assert.equal((await incoming)[0].toString(), "synthetic tunnel");
  assert.deepEqual(stderr, []);
  offer.destroy();
  dial.destroy();
});

test("only a local desktop role file can supply the configured offer endpoint", async t => {
  const { dir, a, port } = await configuration(t);
  const profile = path.join(dir, "desktop.json");
  const config = { version: 1, host, port, fingerprint: "d".repeat(64), route: a.row.id,
    offerSecret: a.offer, caFile: "tls.crt" };
  const write = value => fs.writeFileSync(profile, JSON.stringify(value));
  write(config);
  assert.deepEqual(readDesktopRelay(profile), { hostname: host, port, fingerprint: config.fingerprint,
    route: a.row.id, secret: a.offer, ca: cert });
  for (const invalid of [
    { ...config, role: "dial" }, { ...config, host: "relay.example/path" }, { ...config, host: "server\r\nInjected" },
    { ...config, offerSecret: undefined, dialSecret: a.dial }, { ...config, fingerprint: "" },
    { ...config, caFile: "tls.key" },
  ]) {
    write(invalid);
    assert.throws(() => readDesktopRelay(profile));
  }
});
