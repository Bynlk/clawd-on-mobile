"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { X509Certificate } = require("node:crypto");
const { forge } = require("../plugins/android/lan-deps");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { once } = require("node:events");
const { spawnSync } = require("node:child_process");
const { createRelay, host } = require("../relay/server");
const { connectRelay } = require("../relay/client");
const { readDesktopRelay } = require("../relay/desktop-config");
const { relayFromConfig } = require("../relay/self-host");
const { startPrivate } = require("../relay/private-start");
const { protect, revoke } = require("../relay/revocations");
const { inspectCertificate, renew } = require("../relay/renew");
const { relayCertificate } = require("./relay-certificate");

const pin = "1".repeat(64);
const read = file => JSON.parse(fs.readFileSync(file, "utf8"));
const write = (file, value) => fs.writeFileSync(file, JSON.stringify(value));
const day = 86400000;

async function fixture(t) {
  const base = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-renew-"));
  t.after(() => fs.rmSync(base, { recursive: true, force: true }));
  const original = path.join(base, "original");
  const destination = path.join(base, "renewed");
  const protectedDir = path.join(base, "current");
  const reserved = createRelay(relayCertificate());
  const port = await reserved.listen();
  await reserved.close();
  const active = await startPrivate(host, port, pin, original);
  const config = read(path.join(original, "server.json"));
  protect(config, original, protectedDir);
  const file = path.join(protectedDir, "server.json");
  return { original, destination, file, active };
}

test("renewal stages separate credentials without stopping the old listener and retains revocation state", async t => {
  const { original, destination, file, active } = await fixture(t);
  const prior = readDesktopRelay(path.join(original, "desktop.json"));
  const server = read(file);
  try {
    const now = inspectCertificate(file);
    assert.equal(now.status, "valid");
    assert.equal(now.expires, active.expires);
    assert.equal(inspectCertificate(file, now.expires - day * 14).status, "due");
    assert.equal(inspectCertificate(file, now.expires + 1).status, "expired");
    const result = await renew(file, original, destination);
    assert.notEqual(result.fingerprint, prior.fingerprint);
    assert.deepEqual(read(file), server);
    assert.deepEqual(readDesktopRelay(path.join(original, "desktop.json")), prior);
    const [before, phone] = await Promise.all([connectRelay({ ...prior, role: "offer" }),
      connectRelay({ ...prior, role: "dial", secret: read(path.join(original, "android.json")).dialSecret })]);
    const stillOnline = once(before, "data");
    phone.write("before");
    assert.equal((await stillOnline)[0].toString(), "before");
    before.destroy();
    phone.destroy();
    await assert.rejects(renew(file, original, destination), /directory/);
  } finally { await active.relay.close(); }
  const nextFile = path.join(destination, "server.json");
  const config = read(nextFile);
  assert.deepEqual(config.revocations, server.revocations);
  assert.deepEqual(config.routes, server.routes);
  const relay = relayFromConfig(nextFile);
  t.after(() => relay.close());
  await relay.listen();
  const desktop = readDesktopRelay(path.join(destination, "desktop.json"));
  const phone = read(path.join(destination, "android.json"));
  assert.equal(phone.desktopPin, pin);
  assert.equal(phone.fingerprint, desktop.fingerprint);
  assert.equal(prior.secret, desktop.secret);
  assert.equal(phone.dialSecret, read(path.join(original, "android.json")).dialSecret);
  await assert.rejects(connectRelay({ ...prior, ca: desktop.ca, role: "offer" }), /certificate changed/);
  const [a, b] = await Promise.all([connectRelay({ ...desktop, role: "offer" }),
    connectRelay({ ...desktop, role: "dial", secret: phone.dialSecret })]);
  const received = once(b, "data");
  a.write("renewed");
  assert.equal((await received)[0].toString(), "renewed");
  const closed = once(b, "close");
  revoke(server, desktop.route);
  await closed;
  await assert.rejects(renew(nextFile, destination, destination + "-blocked"), /revoked/);
  await assert.rejects(renew(nextFile, destination, destination + "-blocked", { ifDue: true }), /revoked/);
});

test("conditional staging verifies profiles on a no-op, rejects clock skew and never overwrites output", async t => {
  const { original, destination, file, active } = await fixture(t);
  await active.relay.close();
  const run = () => spawnSync(process.execPath, [require.resolve("../relay/renew"), "renew-if-due", file, original, destination],
    { encoding: "utf8", timeout: 10000 });
  const current = inspectCertificate(file);
  assert.deepEqual(JSON.parse(run().stdout), { staged: false, expires: current.expires, fingerprint: current.fingerprint });
  assert.equal(fs.existsSync(destination), false);
  const phone = path.join(original, "android.json");
  const before = read(phone);
  write(phone, { ...before, dialSecret: pin });
  assert.equal(run().status, 1);
  write(phone, before);
  const key = forge.pki.privateKeyFromPem(fs.readFileSync(path.join(original, "relay.key"), "utf8"));
  const cert = forge.pki.certificateFromPem(fs.readFileSync(path.join(original, "relay.pem"), "utf8"));
  for (const offset of [1, -1]) {
    cert.validity.notBefore = new Date(Date.now() + day * offset);
    cert.validity.notAfter = new Date(Date.now() + day * 12);
    cert.sign(key, forge.md.sha256.create());
    const pem = forge.pki.certificateToPem(cert);
    const fingerprint = new X509Certificate(pem).fingerprint256.replaceAll(":", "").toLowerCase();
    for (const name of ["relay.pem", "desktop-ca.pem"]) fs.writeFileSync(path.join(original, name), pem);
    for (const name of ["desktop.json", "android.json"]) {
      const profile = path.join(original, name);
      write(profile, { ...read(profile), fingerprint });
    }
    const result = run();
    for (const secret of [before.dialSecret, before.route, pin, original]) assert.ok(!(result.stdout + result.stderr).includes(secret));
    if (offset > 0) {
      assert.equal(result.status, 1);
      assert.match(result.stderr, /clock/);
      assert.equal(fs.existsSync(destination), false);
    } else {
      assert.equal(result.status, 0);
      const fresh = path.join(destination, "server.json");
      const staged = inspectCertificate(fresh);
      assert.deepEqual(JSON.parse(result.stdout), { staged: true, expires: staged.expires, fingerprint: staged.fingerprint });
      assert.equal(run().status, 1);
      assert.deepEqual(inspectCertificate(fresh), staged);
      assert.equal(inspectCertificate(file).fingerprint, fingerprint);
    }
  }
});

test("expired private certificate can be renewed offline without enabling the expired service", async t => {
  const { original, destination, file, active } = await fixture(t);
  await active.relay.close();
  const key = forge.pki.privateKeyFromPem(fs.readFileSync(path.join(original, "relay.key"), "utf8"));
  const cert = forge.pki.certificateFromPem(fs.readFileSync(path.join(original, "relay.pem"), "utf8"));
  cert.validity.notBefore = new Date(Date.now() - day * 91);
  cert.validity.notAfter = new Date(Date.now() - day);
  cert.sign(key, forge.md.sha256.create());
  const pem = forge.pki.certificateToPem(cert);
  for (const name of ["relay.pem", "desktop-ca.pem"]) fs.writeFileSync(path.join(original, name), pem);
  const fingerprint = new X509Certificate(pem).fingerprint256.replaceAll(":", "").toLowerCase();
  for (const name of ["desktop.json", "android.json"]) {
    const profile = path.join(original, name);
    write(profile, { ...read(profile), fingerprint });
  }
  const status = spawnSync(process.execPath, [require.resolve("../relay/renew"), "status", file],
    { encoding: "utf8", timeout: 5000 });
  assert.equal(status.status, 3);
  assert.match(status.stdout, /expired/);
  assert.throws(() => relayFromConfig(file), /TLS date/);
  await renew(file, original, destination);
  const fresh = path.join(destination, "server.json");
  assert.equal(inspectCertificate(fresh).status, "valid");
  assert.equal(inspectCertificate(file).status, "expired");
  const relay = relayFromConfig(fresh);
  try { await relay.listen(); } finally { await relay.close(); }
});

test("renewal rejects mismatched roles, endpoint fields and TLS material without publishing a copy", async t => {
  const { original, destination, file, active } = await fixture(t);
  await active.relay.close();
  const phone = path.join(original, "android.json");
  const input = read(phone);
  for (const changes of [{ extra: true }, { dialSecret: "2".repeat(64) }, { fingerprint: "a".repeat(64) },
    { desktopPin: "bad" }, { port: 0 }, { route: "a".repeat(32) }, { host: "0.0.0.0" }]) {
    write(phone, { ...input, ...changes });
    await assert.rejects(renew(file, original, destination), /profile/);
    assert.equal(fs.existsSync(destination), false);
  }
  write(phone, input);
  fs.writeFileSync(path.join(original, "relay.key"), relayCertificate().key);
  const result = spawnSync(process.execPath, [require.resolve("../relay/renew"), "renew", file, original, destination],
    { encoding: "utf8", timeout: 5000 });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /certificate/);
  for (const value of [input.dialSecret, input.route, pin, original]) assert.ok(!result.stderr.includes(value));
  assert.equal(fs.existsSync(destination), false);
});
