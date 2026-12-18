"use strict";

const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const { once } = require("node:events");
const fs = require("node:fs");
const path = require("node:path");
const tls = require("node:tls");
const test = require("node:test");
const { setTimeout: delay } = require("node:timers/promises");
const { createLan } = require("../plugins/android/lan");
const { createRelay, digest, host, protocol } = require("../relay/server");
const { connectRelay, attachLocalService } = require("../relay/client");
const { offerSummaries } = require("../relay/desktop");
const { relayCertificate } = require("./relay-certificate");

const random = size => crypto.randomBytes(size).toString("hex");

const certificate = relayCertificate();
const fingerprint = new crypto.X509Certificate(certificate.cert).fingerprint256.replaceAll(":", "").toLowerCase();

async function fixture(t, limits) {
  const relay = createRelay({ ...certificate, ...limits });
  t.after(() => relay.close());
  const port = await relay.listen();
  function add() {
    const id = random(16);
    const offer = random(32);
    const dial = random(32);
    const config = { offerDigest: digest(offer).toString("hex"), dialDigest: digest(dial).toString("hex") };
    relay.addRoute(id, config);
    const open = (role, overrides) => connectRelay({ port, ca: certificate.cert, route: id, role,
      secret: role === "offer" ? offer : dial, timeoutMs: 1500, ...overrides });
    return { id, offer, dial, open, config };
  }
  return { add, relay, port };
}

async function channel(route) {
  return Promise.all([route.open("offer"), dialOffered(route)]);
}

async function dialOffered(route) {
  for (let attempt = 0; attempt < 25; attempt++) {
    try { return await route.open("dial"); }
    catch (error) {
      if (!error.message.includes("(503)")) throw error;
      await delay(20);
    }
  }
  throw new Error("No companion offer");
}

async function desktop(t) {
  const base = path.join(__dirname, "../.work");
  fs.mkdirSync(base, { recursive: true });
  const dir = fs.mkdtempSync(path.join(base, "relay-lan-test-"));
  const lan = createLan({ dir, allowLoopback: true });
  t.after(async () => {
    await lan.stop();
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { lan, ...(await lan.start(host)) };
}

async function request({ port, pin }, message, tunnel) {
  // Match the current LAN trust model. A synthetic self-signed certificate must
  // prove possession in TLS and match the QR pin before sending application data.
  const socket = tls.connect({ ...(tunnel ? { socket: tunnel } : { host, port }), rejectUnauthorized: false });
  try {
    socket.setTimeout(2000, () => socket.destroy(new Error("Companion timeout")));
    await once(socket, "secureConnect");
    assert.equal(crypto.createHash("sha256").update(socket.getPeerCertificate().raw).digest("hex"), pin, "bad pin");
    socket.write(JSON.stringify(message) + "\n");
    socket.setEncoding("utf8");
    let reply = "";
    for await (const chunk of socket) reply += chunk;
    return JSON.parse(reply);
  } finally {
    socket.destroy();
    tunnel?.destroy();
  }
}

test("desktop offers only the existing identity and authorized summaries through nested TLS", { timeout: 8000 }, async t => {
  const { add, port } = await fixture(t);
  const route = add();
  const peer = await desktop(t);
  const phone = random(32);
  const other = random(32);
  for (const key of [phone, other]) {
    const { token } = JSON.parse((await peer.lan.invite()).invite.text);
    assert.equal((await request(peer, { v: 1, op: "pair", name: "Fixture phone", key, token })).ok, true);
  }
  const [authorized] = peer.lan.snapshot().devices;
  const summary = { id: "one", title: "Fixture", agent: "Codex", project: "Project", updatedAtMillis: 42, activity: "running" };
  peer.lan.setSessions([summary]);
  peer.lan.grant(authorized.id, true);
  peer.lan.activity(authorized.id, true);
  peer.lan.chat(authorized.id, summary.id, "write");
  peer.lan.shareReply(authorized.id, { sessionId: summary.id, text: "only on the LAN", truncated: false, updatedAtMillis: 42 });
  const seen = peer.lan.snapshot().devices[0].lastSeen;
  const stop = offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint, route: route.id,
    secret: route.offer }, peer.lan.relayAcceptor());
  t.after(stop);

  const sync = (key, extra) => ({ v: 1, op: "sync", key, ...extra });
  const through = async message => request(peer, message, await dialOffered(route));
  assert.deepEqual((await through(sync(phone))).sessions, [summary]);
  assert.deepEqual((await through(sync(other))).sessions, []);
  assert.equal((await through(sync(random(32)))).error, "revoked");
  assert.equal((await through(sync(phone, { op: "forget" }))).error, "denied");
  assert.equal((await through(sync(phone, { op: "history" }))).error, "denied");
  assert.equal((await through(sync(phone, { op: "pair", token: random(32), name: "Unknown" }))).error, "denied");
  assert.equal(peer.lan.snapshot().devices[0].lastSeen, seen);
  const direct = await request(peer, sync(phone));
  assert.equal(direct.sessions[0].chat, "write");
  assert.equal(direct.reply.text, "only on the LAN");
  peer.lan.grant(authorized.id, false);
  assert.equal((await through(sync(phone))).allowed, false);

  const waiting = await dialOffered(route);
  const ended = once(waiting, "close");
  stop();
  await ended;
  await assert.rejects(route.open("dial"), /503/);
});

test("desktop relay verifies the outer certificate fingerprint before the upgrade", async t => {
  const { add, port } = await fixture(t);
  const route = add();
  await assert.rejects(connectRelay({ hostname: host, port, ca: certificate.cert, fingerprint: "0".repeat(64),
    route: route.id, role: "offer", secret: route.offer }), /certificate changed/);
  await assert.rejects(route.open("dial"), /503/);
});

test("an existing pairing and its desktop pin work through two outgoing TLS connections", { timeout: 6000 }, async t => {
  const { add } = await fixture(t);
  const route = add();
  const peer = await desktop(t);
  const key = random(32);
  const sync = { v: 1, op: "sync", key };
  const { token } = JSON.parse((await peer.lan.invite()).invite.text);
  assert.equal((await request(peer, { v: 1, op: "pair", name: "Relay test", key, token })).ok, true);
  const phone = peer.lan.snapshot().devices[0].id;
  peer.lan.grant(phone, true);
  const marker = "synthetic relay summary marker";
  peer.lan.setSessions([{ id: "one", title: marker, agent: "Codex", project: "Synthetic", updatedAtMillis: 42 }]);
  const baseline = await request(peer, sync);
  assert.equal(baseline.sessions[0].title, marker);

  const [offer, dial] = await channel(route);
  const transit = [];
  offer.on("data", chunk => transit.push(chunk));
  const local = attachLocalService(offer, peer.port);
  const returned = [];
  local.on("data", chunk => returned.push(chunk));
  assert.deepEqual(await request(peer, sync, dial), baseline);
  for (const chunks of [transit, returned]) {
    const wire = Buffer.concat(chunks);
    assert.equal(wire[0], 0x16);  // TLS handshake record, direction observed after outer TLS.
    assert.equal(wire.includes(key), false);
    assert.equal(wire.includes(marker), false);
  }

  peer.lan.revoke(phone);
  const [laterOffer, laterDial] = await channel(route);
  attachLocalService(laterOffer, peer.port);
  assert.deepEqual(await request(peer, sync, laterDial), { v: 1, ok: false, error: "revoked" });
});

test("reject wrong outer certificate, role, route, or an offline desktop", { timeout: 6000 }, async t => {
  const { add } = await fixture(t);
  const a = add();
  const b = add();
  await assert.rejects(a.open("dial", { ca: relayCertificate().cert }), { code: "DEPTH_ZERO_SELF_SIGNED_CERT" });
  await assert.rejects(a.open("dial", { secret: b.dial }), /\(403\)/);
  await assert.rejects(a.open("offer", { secret: a.dial }), /\(403\)/);
  await assert.rejects(a.open("dial"), /\(503\)/);
});

test("an unexpected desktop fails its inner pin before any business request", { timeout: 6000 }, async t => {
  const { add } = await fixture(t);
  const expected = await desktop(t);
  const wrong = await desktop(t);
  const [offer, dial] = await channel(add());
  attachLocalService(offer, wrong.port);
  await assert.rejects(request(expected, { v: 1, op: "sync", key: random(32) }, dial), /bad pin/);
  assert.deepEqual(wrong.lan.snapshot().devices, []);
});

test("drop a revoked stream without evicting an independent route or reusing old credentials", { timeout: 6000 }, async t => {
  const { add, relay } = await fixture(t);
  const a = add();
  const b = add();
  const pairA = await channel(a);
  const pairB = await channel(b);
  const closed = pairA.map(socket => once(socket, "close"));
  assert.equal(relay.revoke(a.id), true);
  await Promise.all(closed);
  await assert.rejects(a.open("offer"), /\(403\)/);
  assert.throws(() => relay.addRoute(a.id, a.config), /Invalid relay route/);
  const incoming = once(pairB[0], "data");
  pairB[1].write("synthetic bytes");
  assert.equal((await incoming)[0].toString(), "synthetic bytes");

  const pairedClose = once(pairB[0], "close");
  pairB[1].destroy();
  await pairedClose;
  const next = await channel(b);
  const fresh = once(next[0], "data");
  next[1].write("only after reconnect");
  assert.equal((await fresh)[0].toString(), "only after reconnect");
});

test("only one waiting offer and a bounded upgraded request", { timeout: 6000 }, async t => {
  const { add, port } = await fixture(t, { waitMs: 650 });
  const route = add();
  const invalid = tls.connect({ host, port, ca: certificate.cert });
  await once(invalid, "secureConnect");
  invalid.write(`GET /v1/offer/${route.id} HTTP/1.1\r\nHost: ${host}\r\nConnection: Upgrade\r\n`
    + `Upgrade: ${protocol}\r\nAuthorization: Bearer ${route.offer}\r\nContent-Length: 1\r\n\r\nx`);
  let response = "";
  for await (const chunk of invalid) response += chunk.toString();
  assert.match(response, /^HTTP\/1\.1 400/);
  const early = tls.connect({ host, port, ca: certificate.cert });
  await once(early, "secureConnect");
  const terminated = once(early, "close");
  early.resume();
  early.write(`GET /v1/offer/${route.id} HTTP/1.1\r\nHost: ${host}\r\nConnection: Upgrade\r\n`
    + `Upgrade: ${protocol}\r\nAuthorization: Bearer ${route.offer}\r\n\r\n`);
  await delay(30);
  early.write("early payload");
  await terminated;
  await assert.rejects(route.open("dial"), /\(503\)/);
  const results = await Promise.allSettled([route.open("offer"), route.open("offer")]);
  assert.equal(results.every(item => item.status === "rejected"), true);
  assert.equal(results.filter(item => item.reason.message.includes("(409)")).length, 1);
  await assert.rejects(route.open("dial"), /\(503\)/);
});
