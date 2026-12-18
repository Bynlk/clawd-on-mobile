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
const { provision } = require("../relay/provision");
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

function run(command, file, ...extra) {
  const result = spawnSync(process.execPath, [script, command, file, ...extra], { encoding: "utf8", timeout: 5000, windowsHide: true });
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

async function protectedFixture(t) {
  const fixture = await configuration(t);
  const output = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-protected-"));
  t.after(() => fs.rmSync(output, { recursive: true, force: true }));
  const destination = path.join(output, "protected");
  const protectedFile = path.join(destination, "server.json");
  const result = run("protect", fixture.file, destination);
  assert.equal(result.status, 0, result.stderr);
  assert.equal(run("protect", fixture.file, destination).status, 1);
  assert.deepEqual(JSON.parse(fs.readFileSync(fixture.file)), fixture.config);
  const protectedConfig = JSON.parse(fs.readFileSync(protectedFile));
  assert.equal(protectedConfig.version, 2);
  assert.equal(run("check", protectedFile).status, 0);
  return { ...fixture, protectedFile, protectedConfig, destination };
}

test("live revocation ends only its own TLS route and survives a protected configuration rollback", { timeout: 13000 }, async t => {
  const { protectedFile, protectedConfig, port, a, b, file } = await protectedFixture(t);
  const first = relayFromConfig(protectedFile);
  t.after(() => first.close());
  await first.listen();
  const denied = await channel(port, a);
  const [offer, dial] = await channel(port, b);
  const closed = denied.map(socket => once(socket, "close"));
  assert.equal(run("revoke", file, a.row.id).status, 1);
  assert.equal(run("revoke", protectedFile, randomBytes(16).toString("hex")).status, 1);
  for (let attempt = 0; attempt < 2; attempt++) {
    const result = run("revoke", protectedFile, a.row.id);
    assert.equal(result.status, 0, result.stderr);
    for (const value of [a.row.id, a.dial, a.row.offerDigest, a.row.dialDigest]) {
      assert.ok(!(result.stdout + result.stderr).includes(value));
    }
  }
  await Promise.all(closed);
  for (const role of ["offer", "dial"]) await assert.rejects(connect(port, a, role), /403/);
  const next = once(dial, "data");
  offer.write("surviving route");
  assert.equal((await next)[0].toString(), "surviving route");
  await first.close();
  const variant = route();
  variant.row.offerDigest = a.row.dialDigest;
  variant.offer = a.dial;
  for (const record of [a, variant]) {
    fs.writeFileSync(protectedFile, JSON.stringify({ ...protectedConfig, routes: [record.row, b.row] }));
    const restarted = relayFromConfig(protectedFile);
    try {
      await restarted.listen();
      for (const role of ["offer", "dial"]) await assert.rejects(connect(port, record, role), /403/);
      const pair = await channel(port, b);
      for (const socket of pair) socket.destroy();
    } finally { await restarted.close(); }
  }
});

test("concurrent revocation is idempotent and new profiles retain the protected store", { timeout: 8000 }, async t => {
  const { protectedFile, protectedConfig, port, a, destination } = await protectedFixture(t);
  const workers = Array.from({ length: 4 }, () => spawn(process.execPath,
    [script, "revoke", protectedFile, a.row.id], { windowsHide: true, stdio: "ignore" }));
  const results = await Promise.all(workers.map(child => once(child, "exit")));
  assert.ok(results.every(([code]) => code === 0));
  const store = protectedConfig.revocations.directory;
  assert.equal(fs.readdirSync(store).length, 2);
  const input = path.join(destination, "generate.json");
  const output = path.join(destination, "added");
  fs.writeFileSync(input, JSON.stringify({ version: 1, serverFile: "server.json", host, port, desktopPin: "e".repeat(64) }));
  provision(input, output);
  const file = path.join(output, "server.json");
  const current = JSON.parse(fs.readFileSync(file));
  assert.deepEqual(current.revocations, protectedConfig.revocations);
  const desktop = readDesktopRelay(path.join(output, "desktop.json"));
  const phone = JSON.parse(fs.readFileSync(path.join(output, "android.json")));
  const relay = relayFromConfig(file);
  t.after(() => relay.close());
  await relay.listen();
  await assert.rejects(connect(port, a, "offer"), /403/);
  const pair = await channel(port, { row: current.routes.at(-1), offer: desktop.secret, dial: phone.dialSecret });
  const closed = pair.map(socket => once(socket, "close"));
  const published = fs.readdirSync(store).find(name => name.endsWith(".json"));
  fs.unlinkSync(path.join(store, published));
  await Promise.all(closed);
  await assert.rejects(connect(port, a, "offer"), /ECONNREFUSED/);
});

test("revocations are independent of certificate availability and validate the complete route list", async t => {
  const { protectedFile, protectedConfig, a, b } = await protectedFixture(t);
  const offline = { ...protectedConfig, tls: { ...protectedConfig.tls, keyFile: "missing.pem" } };
  fs.writeFileSync(protectedFile, JSON.stringify(offline));
  assert.equal(run("check", protectedFile).status, 1);
  assert.equal(run("revoke", protectedFile, a.row.id).status, 0);
  fs.writeFileSync(protectedFile, JSON.stringify({ ...offline, routes: [b.row, { ...a.row, id: b.row.id }] }));
  assert.equal(run("revoke", protectedFile, b.row.id).status, 1);
  assert.equal(fs.readdirSync(protectedConfig.revocations.directory).length, 2);
});

test("missing revocation identity or malformed records close the listener and prevent restart", { timeout: 8000 }, async t => {
  const { protectedFile, protectedConfig, port, b } = await protectedFixture(t);
  const relay = relayFromConfig(protectedFile);
  t.after(() => relay.close());
  await relay.listen();
  const sockets = await channel(port, b);
  const closed = sockets.map(socket => once(socket, "close"));
  const state = protectedConfig.revocations.directory;
  const malformed = path.join(state, "a".repeat(64) + ".json");
  fs.writeFileSync(malformed, "{}");
  await Promise.all(closed);
  await assert.rejects(connect(port, b, "offer"), /ECONNREFUSED/);
  assert.equal(run("check", protectedFile).status, 1);
  fs.unlinkSync(malformed);
  fs.writeFileSync(path.join(state, "identity"), "0".repeat(32));
  assert.equal(run("check", protectedFile).status, 1);
  fs.unlinkSync(path.join(state, "identity"));
  assert.equal(run("check", protectedFile).status, 1);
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
