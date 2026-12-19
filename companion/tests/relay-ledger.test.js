"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { spawnSync } = require("node:child_process");
const { once } = require("node:events");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { randomBytes } = require("node:crypto");
const { createRelay, host, digest } = require("../relay/server");
const { certificate } = require("../relay/private-start");
const { protect, revoke } = require("../relay/revocations");
const { readRelayConfig, relayFromConfig } = require("../relay/self-host");
const { connectRelay } = require("../relay/client");
const { backup, recover, verify } = require("../relay/ledger-backup");
const { initManager } = require("../relay/manager");

const random = size => randomBytes(size).toString("hex");
const hash = secret => digest(secret).toString("hex");
const cli = (...args) => spawnSync(process.execPath, [require.resolve("../relay/ledger-backup"), ...args],
  { timeout: 10000, encoding: "utf8" });

async function fixture(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "relay-ledger-"));
  const file = (...names) => path.join(dir, ...names);
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const tls = certificate(host);
  fs.writeFileSync(file("relay.key"), tls.key);
  fs.writeFileSync(file("relay.pem"), tls.cert);
  const server = createRelay(tls);
  const port = await server.listen();
  await server.close();
  const clients = [1, 2].map(() => ({ id: random(16), offer: random(32), dial: random(32) }));
  const routes = clients.map(({ id, offer, dial }) => ({ id, offerDigest: hash(offer), dialDigest: hash(dial) }));
  protect({ version: 1, routes, listen: { host, port }, tls: { keyFile: "relay.key", certFile: "relay.pem" } },
    dir, file("live"));
  const source = file("live", "server.json");
  const config = readRelayConfig(source);
  const fingerprint = new (require("node:crypto").X509Certificate)(tls.cert).fingerprint256.replaceAll(":", "").toLowerCase();
  function connect(index, role) {
    return connectRelay({ hostname: host, port, role, secret: clients[index][role], route: clients[index].id,
      fingerprint, ca: tls.cert, timeoutMs: 2000 });
  }
  return { file, source, config, clients, connect };
}

test("restored server retains withdrawals and passes live TLS traffic only on the retained route", async t => {
  const { file, source, config, clients, connect } = await fixture(t);
  const first = backup(source, file("first"));
  assert.equal(first.count, 0);
  revoke(config, clients[0].id);
  const copy = file("copy");
  const result = cli("backup", source, copy);
  assert.equal(result.status, 0, result.stderr);
  const latest = JSON.parse(result.stdout);
  assert.deepEqual(Object.keys(latest).sort(), ["checksum", "count"]);
  assert.equal(latest.count, 1);
  assert.notEqual(latest.checksum, first.checksum);
  assert.equal(cli("verify", copy, latest.checksum, source).status, 0);
  assert.throws(() => verify(file("first"), first.checksum, source));
  assert.throws(() => verify(file("first"), latest.checksum));
  await assert.rejects(recover(source, file("first"), first.checksum, file("stale")));
  assert.equal(fs.existsSync(file("stale")), false);
  const contents = fs.readdirSync(copy).map(name => fs.readFileSync(path.join(copy, name), "utf8")).join("");
  for (const client of clients) for (const key of [client.offer, client.dial]) {
    assert.ok(!(contents + result.stdout + result.stderr).includes(key));
  }
  fs.renameSync(config.revocations.directory, file("lost"));
  await assert.rejects(recover(source, copy, latest.checksum, config.revocations.directory));
  assert.equal(fs.existsSync(config.revocations.directory), false);
  assert.equal(cli("recover", source, copy, latest.checksum, file("restored")).status, 0);
  const restored = file("restored", "server.json");
  const relay = relayFromConfig(restored);
  t.after(() => relay.close());
  await relay.listen();
  await assert.rejects(connect(0, "dial"), /403/);
  const [a, b] = await Promise.all([connect(1, "offer"), connect(1, "dial")]);
  try {
    const signal = AbortSignal.timeout(2000);
    const received = Promise.all([once(a, "data", { signal }), once(b, "data", { signal })]);
    a.write("a"); b.write("b");
    const [[offer], [dial]] = await received;
    assert.equal(offer.toString(), "b");
    assert.equal(dial.toString(), "a");
  } finally { a.destroy(); b.destroy(); }
  await assert.rejects(recover(source, copy, latest.checksum, file("restored")));
});

test("damaged, linked, unrelated and mismatched backup inputs fail closed", async t => {
  const { source, config, clients, file } = await fixture(t);
  initManager(file("managed"), host, 8443);
  const managed = file("managed", "manager.json");
  const isolated = backup(managed, file("managed-copy"));
  assert.deepEqual(verify(file("managed-copy"), isolated.checksum, managed), isolated);
  await assert.rejects(recover(managed, file("managed-copy"), isolated.checksum, file("invalid")));
  await assert.rejects(recover(source, file("managed-copy"), isolated.checksum, file("wrong")));
  assert.throws(() => backup(source, path.join(config.revocations.directory, "nested")));
  const junction = file("junction");
  fs.symlinkSync(config.revocations.directory, junction, process.platform === "win32" ? "junction" : "dir");
  assert.throws(() => backup(source, path.join(junction, "nested")));
  revoke(config, clients[0].id);
  const copy = file("copy");
  const { checksum } = backup(source, copy);
  assert.throws(() => backup(source, copy));
  assert.throws(() => verify(copy, random(32)));
  const record = fs.readdirSync(copy).find(name => name.endsWith(".json"));
  fs.appendFileSync(path.join(copy, record), " ");
  assert.throws(() => verify(copy, checksum));
  await assert.rejects(recover(source, copy, checksum, file("bad")));
  assert.equal(fs.existsSync(file("bad")), false);
  const result = cli("verify", copy, checksum);
  assert.equal(result.status, 1);
  assert.doesNotMatch(result.stderr, /identity.*[a-f0-9]{32}/);
});

test("a withdrawal racing the copy prevents a successful backup", async t => {
  const { source, config, clients, file } = await fixture(t);
  const write = fs.writeFileSync;
  const copy = file("race");
  t.mock.method(fs, "writeFileSync", (target, ...args) => {
    write(target, ...args);
    if (target === path.join(copy, "identity")) revoke(config, clients[1].id);
  });
  assert.throws(() => backup(source, copy));
  assert.equal(backup(source, file("fresh")).count, 1);
});
