"use strict";

const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const { once } = require("node:events");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const tls = require("node:tls");
const test = require("node:test");
const { setTimeout: delay } = require("node:timers/promises");
const { createLan } = require("../plugins/android/lan");
const { createRelay, digest, host, protocol } = require("../relay/server");
const { connectRelay, attachLocalService } = require("../relay/client");
const { offerSummaries } = require("../relay/desktop");
const { readDesktopRelay } = require("../relay/desktop-config");
const { relayFromConfig } = require("../relay/self-host");
const { provision } = require("../relay/provision");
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

async function desktop(t, options = {}) {
  const base = path.join(__dirname, "../.work");
  fs.mkdirSync(base, { recursive: true });
  const dir = fs.mkdtempSync(path.join(base, "relay-lan-test-"));
  const lan = createLan({ dir, allowLoopback: true, ...options });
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

test("a single desktop serves four simultaneous phone handshakes without repeating any request", { timeout: 6000 }, async t => {
  const { add, port } = await fixture(t);
  const route = add();
  const paired = [];
  const stop = offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint, route: route.id,
    secret: route.offer }, socket => {
    paired.push(socket);
    socket.pipe(socket);
    return true;
  });
  t.after(stop);
  const initial = await dialOffered(route);
  initial.destroy();
  await delay(80);
  const phones = await Promise.all(Array.from({ length: 4 }, () => route.open("dial")));
  const replies = phones.map((phone, index) => {
    const read = once(phone, "data");
    phone.write(String(index));
    return read.then(([bytes]) => bytes.toString());
  });
  assert.deepEqual(await Promise.all(replies), ["0", "1", "2", "3"]);
  assert.equal(paired.length, 5);
  await assert.rejects(route.open("dial"), /503/);
  phones.forEach(phone => phone.destroy());
});

test("waiting phone handshakes drop early content, expire, and close immediately on revoke", { timeout: 6000 }, async t => {
  const { add, relay, port } = await fixture(t);
  const route = add();
  const early = tls.connect({ host, port, ca: certificate.cert });
  await once(early, "secureConnect");
  const response = [];
  early.on("data", chunk => response.push(chunk));
  const closed = once(early, "close");
  early.write(`GET /v1/dial/${route.id} HTTP/1.1\r\nHost: ${host}\r\nConnection: Upgrade\r\n`
    + `Upgrade: ${protocol}\r\nAuthorization: Bearer ${route.dial}\r\n\r\n`);
  await delay(40);
  early.write("early content");
  await closed;
  assert.equal(response.length, 0);
  await assert.rejects(route.open("dial"), /503/);
  const waiting = Array.from({ length: 4 }, () => assert.rejects(route.open("dial"), error =>
    error.code === "ECONNRESET" || error.message.includes("(403)")));
  await delay(80);
  assert.equal(relay.revoke(route.id), true);
  await Promise.all(waiting);
  await assert.rejects(route.open("offer"), /403/);
});

test("a healthy idle desktop stays reachable across offer renewal", { timeout: 6000 }, async t => {
  const { add, port } = await fixture(t, { waitMs: 150 });
  const route = add();
  const stop = offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint, route: route.id,
    secret: route.offer }, socket => { socket.pipe(socket); return true; });
  t.after(stop);
  const initial = await dialOffered(route);
  initial.destroy();
  await delay(560);
  const phone = await route.open("dial");
  const read = once(phone, "data");
  phone.write("ready");
  assert.equal((await read)[0].toString(), "ready");
  phone.destroy();
});

test("relay setup can only be claimed once by the selected direct phone during its original visit", async t => {
  let clock = Date.now();
  const peer = await desktop(t, { now: () => clock });
  const { add, port } = await fixture(t);
  const route = add();
  const phone = random(32), second = random(32);
  for (const key of [phone, second]) {
    const { token } = JSON.parse((await peer.lan.invite()).invite.text);
    assert.ok((await request(peer, { v: 1, op: "pair", name: "Phone", key, token })).ok);
  }
  const endpoint = { hostname: host, port, ca: certificate.cert, fingerprint, route: route.id, secret: route.offer };
  const profile = { version: 1, host, port, fingerprint, route: route.id, dialSecret: route.dial, desktopPin: peer.pin };
  const accept = peer.lan.relayAcceptor(false, false, false, null, endpoint);
  const stop = offerSummaries(endpoint, accept);
  t.after(stop);
  const device = () => peer.lan.snapshot().devices[0];
  const { id, profileLease } = device();
  assert.ok(profileLease);
  const grant = (values = {}, lease = profileLease) => accept.shareProfile(id, lease, { ...profile, ...values });
  const take = (key = phone) => request(peer, { v: 1, op: "takeRelayProfile", key });
  const sync = () => request(peer, { v: 1, op: "sync", key: phone });
  assert.equal((await take()).ok, false);
  for (const bad of [{ desktopPin: random(32) }, { route: random(16) }, { host: "localhost" }, { port: 0 },
    { dialSecret: route.offer }, { fingerprint: random(32) }, { offerSecret: route.offer }, { version: 2 }]) {
    assert.throws(() => grant(bad));
  }
  grant();
  assert.equal(device().profilePending, true);
  assert.throws(() => grant());
  assert.ok(!JSON.stringify(peer.lan.snapshot()).includes(profile.dialSecret));
  assert.ok(!JSON.stringify(await sync()).includes(profile.dialSecret));
  assert.equal((await request(peer, { v: 1, key: phone, op: "takeRelayProfile" }, await dialOffered(route))).ok, false);
  assert.equal((await take(second)).ok, false);
  assert.equal((await take(random(32))).ok, false);
  const replies = await Promise.all([take(), take()]);
  assert.deepEqual(replies.filter(item => item.ok), [{ v: 1, ok: true, profile }]);
  assert.equal((await take()).ok, false);
  assert.ok(!device().allowed && !device().profilePending);
  grant();
  accept.cancelProfile(id);
  assert.equal((await take()).ok, false);
  grant();
  for (let i = 0; i < 12; i++) { clock += 10000; await sync(); }
  assert.equal((await take()).ok, false);
  grant();
  clock += 17000;
  await sync();
  assert.equal((await take()).ok, false);
  assert.throws(() => grant());
  grant({}, device().profileLease);
  accept.close();
  assert.equal((await take()).ok, false);
  assert.throws(() => grant({}, device().profileLease));
  const next = peer.lan.relayAcceptor(false, false, false, null, endpoint);
  next.shareProfile(id, device().profileLease, profile);
  peer.lan.revoke(id);
  assert.equal((await take()).ok, false);
  next.close();
});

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
  assert.deepEqual((await through({ ...sync(phone), op: "syncInteractive" })).sessions, [summary]);
  assert.deepEqual((await through(sync(other))).sessions, []);
  assert.equal((await through(sync(random(32)))).error, "revoked");
  assert.equal((await through(sync(phone, { op: "forget" }))).error, "denied");
  assert.equal((await through(sync(phone, { op: "history" }))).error, "denied");
  assert.equal((await through(sync(phone, { op: "noticeState" }))).error, "denied");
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

test("relay background notices require explicit desktop scope and rotate their own baseline", { timeout: 8000 }, async t => {
  let calls = 0;
  let inFlight;
  const peer = await desktop(t, { requestNoticeState: async () => {
    calls++;
    if (inFlight) await inFlight.promise;
    return { ok: true, items: [{ id: "one", activity: "attention", body: "never transported" }] };
  } });
  const { add, port } = await fixture(t);
  const route = add();
  const key = random(32);
  const { token } = JSON.parse((await peer.lan.invite()).invite.text);
  assert.equal((await request(peer, { v: 1, op: "pair", name: "Fixture", key, token })).ok, true);
  const [phone] = peer.lan.snapshot().devices;
  peer.lan.grant(phone.id, true);
  const offer = backgroundNotices => offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint,
    route: route.id, secret: route.offer }, peer.lan.relayAcceptor(backgroundNotices));
  const notice = { v: 1, op: "noticeState", key };
  const through = async () => request(peer, notice, await dialOffered(route));
  const stopSummary = offer(false);
  t.after(stopSummary);
  assert.equal((await through()).error, "denied");
  assert.equal(calls, 0);
  stopSummary();

  const stopNotice = offer(true);
  t.after(stopNotice);
  assert.equal((await through()).error, "denied");
  assert.equal(calls, 0);
  peer.lan.activity(phone.id, true);
  const initial = await through();
  assert.deepEqual(initial.items, [{ id: "one", activity: "attention" }]);
  assert.equal((await through()).epoch, initial.epoch);
  assert.notEqual((await request(peer, notice)).epoch, initial.epoch);
  assert.equal(peer.lan.snapshot().devices[0].lastSeen, phone.lastSeen);

  inFlight = Promise.withResolvers();
  const before = calls;
  const late = through();
  for (let i = 0; i < 50 && calls === before; i++) await delay(10);
  assert.ok(calls > before);
  peer.lan.activity(phone.id, false);
  inFlight.resolve();
  assert.equal((await late).error, "denied");
  inFlight = null;
  peer.lan.activity(phone.id, true);
  stopNotice();
  const reopened = offer(true);
  t.after(reopened);
  assert.notEqual((await through()).epoch, initial.epoch);
});

test("desktop relay verifies the outer certificate fingerprint before the upgrade", async t => {
  const { add, port } = await fixture(t);
  const route = add();
  await assert.rejects(connectRelay({ hostname: host, port, ca: certificate.cert, fingerprint: "0".repeat(64),
    route: route.id, role: "offer", secret: route.offer }), /certificate changed/);
  await assert.rejects(route.open("dial"), /503/);
});

test("decision notices are anonymous, direct, and restricted to an authorized paired phone", { timeout: 12000 }, async t => {
  let now = Date.now();
  let nominated;
  const token = "0".repeat(32);
  const peer = await desktop(t, { now: () => now, requestDecisionNotice: (id, _signal, _route, claude) =>
    ({ ok: true, pending: id === nominated ? (claude ? "c".repeat(32) : token) : null, title: "Private title" }) });
  const phone = random(32), other = random(32);
  for (const key of [phone, other]) {
    const { token } = JSON.parse((await peer.lan.invite()).invite.text);
    await request(peer, { v: 1, op: "pair", name: "Fixture", key, token });
  }
  const [a, b] = peer.lan.snapshot().devices;
  nominated = a.id;
  const packet = { v: 1, op: "decisionNoticeState", key: phone };
  const claude = { ...packet, op: "claudeNoticeState" };
  assert.equal((await request(peer, claude)).error, "denied");
  assert.equal((await request(peer, packet)).error, "denied");
  for (const id of [a.id, b.id]) { peer.lan.grant(id, true); peer.lan.activity(id, true); }
  now += 16001;
  assert.deepEqual(await request(peer, packet), { v: 1, ok: true, pending: token });
  assert.deepEqual(await request(peer, claude), { v: 1, ok: true, pending: "c".repeat(32) });
  assert.deepEqual(await request(peer, { ...claude, key: other }), { v: 1, ok: true, pending: null });
  assert.deepEqual(await request(peer, { ...packet, key: other }), { v: 1, ok: true, pending: null });
  assert.equal(peer.lan.snapshot().devices[0].online, false);
  const { add, port } = await fixture(t);
  const route = add();
  const accept = peer.lan.relayAcceptor(true, true);
  const stop = offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint, route: route.id, secret: route.offer }, accept);
  assert.equal((await request(peer, claude, await dialOffered(route))).error, "denied");
  t.after(() => { stop(); accept.close(); });
  assert.equal((await request(peer, packet, await dialOffered(route))).error, "denied");
  peer.lan.activity(a.id, false);
  assert.equal((await request(peer, packet)).error, "denied");
});

test("managed relay decisions require fresh foreground presence and isolated anonymous notices", { timeout: 15000 }, async t => {
  const calls = [];
  let now = Date.now();
  const run = random(16), pending = random(16);
  const peer = await desktop(t, { now: () => now,
    requestDecisionNotice: (deviceId, signal, route) => ({ ok: true, pending: route === run ? pending : null, private: "hidden" }),
    requestQuestion: async command => { calls.push(command); return { ok: true, items: [] }; } });
  const { add, port } = await fixture(t);
  const route = add();
  const phone = random(32), other = random(32);
  for (const key of [phone, other]) {
    const { token } = JSON.parse((await peer.lan.invite()).invite.text);
    await request(peer, { v: 1, op: "pair", name: "Same phone", key, token });
  }
  const [a, b] = peer.lan.snapshot().devices;
  for (const d of [a, b]) peer.lan.grant(d.id, true);
  now += 16001;
  const accept = peer.lan.relayAcceptor(true, false, false, run);
  const stop = offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint, route: route.id, secret: route.offer }, accept);
  t.after(() => { stop(); accept.close(); });
  const through = async (op, fields = {}) => request(peer, { v: 1, key: phone, op, ...fields }, await dialOffered(route));
  assert.equal((await through("decisionNoticeState")).error, "denied");
  peer.lan.activity(a.id, true);
  assert.deepEqual(await through("decisionNoticeState"), { v: 1, ok: true, pending });
  assert.equal((await request(peer, { v: 1, op: "decisionNoticeState", key: phone })).pending, null);
  assert.equal(peer.lan.snapshot().devices[0].online, false);
  assert.equal(peer.lan.snapshot().devices[0].relayOnline, false);
  assert.equal((await through("syncHistory")).decisionEpoch, undefined);
  const { decisionEpoch } = await through("syncInteractive");
  assert.match(decisionEpoch, /^[0-9a-f]{32}$/);
  assert.notEqual((await through("syncInteractive", { key: other })).decisionEpoch, decisionEpoch);
  assert.equal((await through("questionForms")).error, "denied");
  assert.equal((await through("questionForms", { key: other, decisionEpoch })).error, "denied");
  assert.equal((await through("readApprovals", { decisionEpoch })).error, "denied");
  assert.equal((await through("history", { decisionEpoch })).error, "denied");
  assert.equal((await through("commandApprovals", { decisionEpoch })).ok, true);
  assert.deepEqual(calls, [{ op: "commandApprovals", deviceId: a.id, decisionRoute: run, decisionEpoch }]);
  now += 16001;
  assert.equal((await through("questionForms", { decisionEpoch })).error, "denied");
  const fresh = (await through("syncInteractive")).decisionEpoch;
  assert.notEqual(fresh, decisionEpoch);
  peer.lan.grant(a.id, false);
  assert.equal((await through("questionForms", { decisionEpoch: fresh })).error, "denied");
  assert.equal((await through("decisionNoticeState")).error, "denied");
  assert.equal(calls.length, 1);
});

test("relay sending requires an interactive lease and its exact write epoch inside TLS", { timeout: 12000 }, async t => {
  const calls = [];
  const peer = await desktop(t, { requestChat: async command => {
    calls.push(command);
    return { ok: true, status: "queued" };
  } });
  const { add, port } = await fixture(t);
  const route = add();
  const phone = random(32), other = random(32);
  for (const key of [phone, other]) {
    const { token } = JSON.parse((await peer.lan.invite()).invite.text);
    await request(peer, { v: 1, op: "pair", name: "Fixture", key, token });
  }
  const [a, b] = peer.lan.snapshot().devices;
  peer.lan.grant(a.id, true);
  peer.lan.grant(b.id, true);
  peer.lan.setSessions(["a", "b"].map(id => ({ id, title: "Same", project: "Fixture", agent: "Codex", updatedAtMillis: 42 })));
  const accept = peer.lan.relayAcceptor(false, true, true);
  const stop = offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint, route: route.id, secret: route.offer }, accept);
  t.after(() => { stop(); accept.close(); });
  const through = async (key, op, fields = {}) => request(peer, { v: 1, key, op, ...fields }, await dialOffered(route));
  const operationId = random(16), epoch = random(16);
  const target = { sessionId: "a", operationId, chatEpoch: epoch };
  const send = { ...target, text: "isolated relay draft" };
  await through(phone, "syncHistory");
  const legacyLease = peer.lan.snapshot().devices[0].relayLease;
  assert.throws(() => peer.lan.shareRelayHistory(a.id, "a", true, legacyLease, "write", epoch));
  const initial = await through(phone, "syncInteractive");
  assert.equal(initial.sessions[0].chat, undefined);
  const lease = peer.lan.snapshot().devices[0].relayLease;
  assert.notEqual(lease, legacyLease);
  peer.lan.chat(a.id, "b", "write");
  assert.equal((await through(phone, "send", { ...send, sessionId: "b" })).error, "denied");
  peer.lan.shareRelayHistory(a.id, "a", true, lease, "read");
  const readEpoch = (await through(phone, "syncInteractive")).sessions[0].chatEpoch;
  assert.equal((await through(phone, "send", { ...send, chatEpoch: readEpoch })).error, "denied");
  peer.lan.shareRelayHistory(a.id, "a", true, lease, "write", epoch);
  assert.equal((await through(phone, "syncInteractive")).sessions[0].chat, "write");
  await through(other, "syncInteractive");
  assert.equal((await through(other, "send", send)).error, "denied");
  assert.equal((await through(phone, "send", { ...send, chatEpoch: readEpoch })).error, "denied");
  assert.equal((await through(phone, "send", send)).status, "queued");
  assert.equal((await through(phone, "result", target)).status, "queued");
  assert.deepEqual(calls, [
    { op: "send", deviceId: a.id, sessionId: "a", operationId, text: send.text, relay: true, lease, relayEpoch: epoch },
    { op: "result", deviceId: a.id, sessionId: "a", operationId, relay: true, lease, relayEpoch: epoch },
  ]);
  const legacy = await through(phone, "syncHistory");
  assert.equal(legacy.sessions[0].chat, undefined);
  assert.equal((await through(phone, "result", target)).error, "denied");
  assert.equal(calls.length, 2);
});

test("relay history needs a foreground relay lease and a fresh read-only grant for the exact phone and session", { timeout: 12000 }, async t => {
  let now = Date.now();
  let wait;
  let entered;
  const requests = [];
  const peer = await desktop(t, { now: () => now, requestChat: async input => {
    requests.push(input);
    entered?.resolve();
    if (wait) await wait.promise;
    return { ok: true, before: null, messages: [{ id: "0".repeat(32), role: "assistant", text: "Isolated history", at: 42, truncated: false }] };
  } });
  const { add, port } = await fixture(t);
  const route = add();
  const phone = random(32), other = random(32);
  for (const key of [phone, other]) {
    const { token } = JSON.parse((await peer.lan.invite()).invite.text);
    await request(peer, { v: 1, op: "pair", name: "Fixture", key, token });
  }
  const [a, b] = peer.lan.snapshot().devices;
  peer.lan.grant(a.id, true);
  peer.lan.grant(b.id, true);
  peer.lan.setSessions(["one", "two"].map(id => ({ id, title: id, project: "Fixture", agent: "Codex", updatedAtMillis: 42 })));
  const accept = peer.lan.relayAcceptor(false, true);
  const stop = offerSummaries({ hostname: host, port, ca: certificate.cert, fingerprint, route: route.id, secret: route.offer }, accept);
  t.after(() => { stop(); accept.close(); });
  const through = async (key, op, fields = {}) => request(peer, { v: 1, key, op, ...fields }, await dialOffered(route));
  await through(phone, "sync");
  assert.throws(() => peer.lan.shareRelayHistory(a.id, "one", true), /unavailable/i);
  await through(phone, "syncHistory");
  const lease = peer.lan.snapshot().devices[0].relayLease;
  peer.lan.chat(a.id, "two", "read");
  peer.lan.shareRelayHistory(a.id, "one", true, lease);
  const { sessions } = await through(phone, "syncHistory");
  const [{ chat, chatEpoch }] = sessions;
  assert.equal(chat, "read");
  const current = await through(phone, "syncInteractive");
  assert.deepEqual(current.sessions, sessions);
  const readOnly = peer.lan.snapshot().devices[0];
  assert.equal(readOnly.relayInteractive, false);
  assert.equal(readOnly.relayLease, lease);
  assert.throws(() => peer.lan.shareRelayHistory(a.id, "one", true, lease, "write", random(16)));
  assert.equal(sessions[1].chat, undefined);
  assert.equal((await through(phone, "sync")).sessions[0].chat, undefined);
  assert.equal((await through(other, "syncHistory")).sessions[0].chat, undefined);
  assert.equal(peer.lan.snapshot().devices[0].lastSeen, a.lastSeen);
  const target = { sessionId: "one", chatEpoch };
  assert.equal((await through(phone, "history", { sessionId: "one" })).error, "denied");
  assert.equal((await through(phone, "history", { ...target, activity: true })).error, "denied");
  assert.equal((await through(phone, "history", { ...target, sessionId: "two" })).error, "denied");
  assert.equal((await through(other, "history", target)).error, "denied");
  assert.equal((await through(phone, "send", { ...target, text: "No write", operationId: "a".repeat(32) })).error, "denied");
  assert.equal((await through(phone, "questionForms")).error, "denied");
  assert.equal((await through(phone, "history", target)).messages[0].text, "Isolated history");
  assert.deepEqual(requests, [{ op: "history", sessionId: "one", deviceId: a.id, relay: true, lease }]);
  entered = Promise.withResolvers();
  wait = Promise.withResolvers();
  const stale = through(phone, "history", target);
  await entered.promise;
  peer.lan.shareRelayHistory(a.id, "one", false);
  peer.lan.shareRelayHistory(a.id, "one", true, lease);
  wait.resolve();
  assert.equal((await stale).error, "denied");
  assert.equal((await through(phone, "history", target)).error, "denied");
  now += 16001;
  assert.equal((await through(phone, "syncHistory")).sessions[0].chat, undefined);
  assert.throws(() => peer.lan.shareRelayHistory(a.id, "one", true, lease), /unavailable/i);
  assert.equal(peer.lan.snapshot().devices[0].online, false);
});

test("generated server, desktop and phone files work with an existing pinned pairing", { timeout: 8000 }, async t => {
  const temp = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-provision-"));
  const resolve = name => path.join(temp, name);
  const output = resolve("output");
  const second = resolve("second");
  let relay;
  let stop;
  t.after(async () => {
    stop?.();
    await relay?.close();
    for (const dir of [output, second]) {
      if (!fs.existsSync(dir)) continue;
      for (const name of ["server.json", "desktop.json", "android.json", "desktop-ca.pem"]) {
        fs.rmSync(path.join(dir, name), { force: true });
      }
      fs.rmdirSync(dir);
    }
    for (const name of ["relay-key.pem", "relay-cert.pem", "server.json", "generate.json"]) {
      fs.rmSync(resolve(name), { force: true });
    }
    fs.rmdirSync(temp);
  });
  const peer = await desktop(t);
  const key = random(32);
  const { token } = JSON.parse((await peer.lan.invite()).invite.text);
  assert.equal((await request(peer, { v: 1, op: "pair", name: "Fixture", key, token })).ok, true);
  peer.lan.grant(peer.lan.snapshot().devices[0].id, true);
  peer.lan.setSessions([{ id: "one", title: "Provisioned route", agent: "Codex", project: "Example", updatedAtMillis: 42 }]);

  const reserved = createRelay(certificate);
  const port = await reserved.listen();
  await reserved.close();
  const existing = { id: random(16), offerDigest: random(32), dialDigest: random(32) };
  const base = { version: 1, listen: { host, port }, tls: { keyFile: "relay-key.pem", certFile: "relay-cert.pem" },
    routes: [existing] };
  const input = { version: 1, host, port, serverFile: "server.json", desktopPin: peer.pin, caFile: "relay-cert.pem" };
  const original = JSON.stringify(base);
  fs.writeFileSync(resolve("server.json"), original);
  fs.writeFileSync(resolve("relay-key.pem"), certificate.key);
  fs.writeFileSync(resolve("relay-cert.pem"), certificate.cert);
  const generate = settings => {
    fs.writeFileSync(resolve("generate.json"), JSON.stringify(settings));
    provision(resolve("generate.json"), output);
  };

  assert.throws(() => generate({ ...input, host: "mismatch.example" }), /certificate name/);
  assert.throws(() => generate({ ...input, caFile: "relay-key.pem" }), /TLS or route/);
  assert.equal(fs.existsSync(output), false);
  fs.writeFileSync(resolve("server.json"), JSON.stringify({ ...base, routes: Array.from({ length: 32 }, () => ({
    id: random(16), offerDigest: random(32), dialDigest: random(32),
  })) }));
  assert.throws(() => generate(input), /route capacity/);
  assert.equal(fs.existsSync(output), false);
  fs.writeFileSync(resolve("server.json"), original);
  const cli = require("node:child_process").execFileSync(process.execPath, [
    path.join(__dirname, "../relay/provision.js"), resolve("generate.json"), output,
  ], { encoding: "utf8", windowsHide: true, timeout: 5000 });
  assert.equal(cli.trim(), "Relay configuration files generated");
  assert.throws(() => generate(input), /new output directory/);
  assert.equal(fs.readFileSync(resolve("server.json"), "utf8"), original);

  const serverFile = path.join(output, "server.json");
  const desktopFile = path.join(output, "desktop.json");
  const phoneFile = path.join(output, "android.json");
  const remote = readDesktopRelay(desktopFile);
  const phone = JSON.parse(fs.readFileSync(phoneFile, "utf8"));
  const serverText = fs.readFileSync(serverFile, "utf8");
  const local = JSON.parse(serverText);
  assert.deepEqual(local.routes[0], existing);
  assert.equal(local.routes[1].offerDigest, digest(remote.secret).toString("hex"));
  assert.equal(local.routes[1].dialDigest, digest(phone.dialSecret).toString("hex"));
  assert.equal(remote.fingerprint, phone.fingerprint);
  assert.equal(phone.desktopPin, peer.pin);
  assert.ok(!serverText.includes(phone.dialSecret) && !serverText.includes(remote.secret));
  assert.ok(!fs.readFileSync(desktopFile, "utf8").includes(phone.dialSecret));
  assert.ok(!fs.readFileSync(phoneFile, "utf8").includes(remote.secret));
  assert.deepEqual(fs.readdirSync(output).sort(), ["android.json", "desktop-ca.pem", "desktop.json", "server.json"]);

  provision(resolve("generate.json"), second);
  const next = readDesktopRelay(path.join(second, "desktop.json"));
  assert.notEqual(next.route, remote.route);
  assert.notEqual(next.secret, remote.secret);
  assert.notEqual(JSON.parse(fs.readFileSync(path.join(second, "android.json"), "utf8")).dialSecret, phone.dialSecret);

  relay = relayFromConfig(serverFile);
  await relay.listen();
  stop = offerSummaries(remote, peer.lan.relayAcceptor());
  const dial = await dialOffered({ open: role => connectRelay({ hostname: phone.host, port: phone.port,
    ca: remote.ca, fingerprint: phone.fingerprint, route: phone.route, role, secret: phone.dialSecret, timeoutMs: 1500 }) });
  const read = await request({ ...peer, pin: phone.desktopPin }, { v: 1, op: "sync", key }, dial);
  assert.equal(read.sessions[0].title, "Provisioned route");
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
