"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const net = require("node:net");
const tls = require("node:tls");
const { once } = require("node:events");
const crypto = require("node:crypto");
const { createLan, privateIPv4 } = require("../plugins/android/lan");

const host = "127.0.0.1";
const key = () => crypto.randomBytes(32).toString("hex");
const pair = (key, token) => ({ v: 1, op: "pair", name: "测试手机", key, token });
const sync = key => ({ v: 1, op: "sync", key });

function fixture(t) {
  const base = path.join(__dirname, "../.work");
  fs.mkdirSync(base, { recursive: true });
  const dir = fs.mkdtempSync(path.join(base, "lan-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  let time = Date.now();
  function create(onChange, codec) {
    const server = createLan({ dir, codec, onChange, allowLoopback: true, now: () => time });
    t.after(() => server.stop());
    return server;
  }
  return { create, dir, advance: (ms = 120001) => { time += ms; } };
}

async function request({ host, port, pin }, message) {
  const socket = tls.connect({ host, port, rejectUnauthorized: false });
  try {
    socket.setTimeout(3000, () => socket.destroy(Error("timeout")));
    await once(socket, "secureConnect");
    assert.equal(crypto.createHash("sha256").update(socket.getPeerCertificate().raw).digest("hex"), pin, "bad pin");
    socket.write(typeof message === "string" ? message : JSON.stringify(message) + "\n");
    let data = "";
    socket.setEncoding("utf8");
    for await (const chunk of socket) data += chunk;
    return data ? JSON.parse(data) : null;
  } finally {
    socket.destroy();
  }
}

test("LAN requires explicit private IPv4 and stays offline by default", async t => {
  const { dir } = fixture(t);
  const lan = createLan({ dir });
  for (const ip of ["0.0.0.0", host, "localhost", "::", "172.32.0.1", "169.254.1.1", "8.8.8.8", "10.01.0.1"]) {
    await assert.rejects(lan.start(ip), /Private IPv4/);
  }
  for (const ip of ["10.1.2.3", "172.16.0.1", "172.31.255.1", "192.168.1.1"]) assert.ok(privateIPv4(ip));
  await assert.rejects(lan.invite(), /Offline/);
  assert.equal(lan.snapshot().running, false);
  assert.deepEqual(fs.readdirSync(dir), []);
});

test("pinned TLS, expiry, rotated and concurrent one-use invites, strict request shape", async t => {
  const { create, advance } = fixture(t);
  const lan = create();
  const peer = await lan.start(host);
  const first = (await lan.invite()).invite;
  assert.match(first.qr, /^data:image\/gif;base64,/);
  const { token } = JSON.parse(first.text);
  const req = pair(key(), token);
  await assert.rejects(request({ ...peer, pin: key() }, req), /bad pin/);
  advance();
  assert.equal((await request(peer, req)).error, "expired");
  const old = JSON.parse((await lan.invite()).invite.text);
  const fresh = JSON.parse((await lan.invite()).invite.text);
  assert.equal((await request(peer, pair(key(), old.token))).error, "invalid");
  const valid = pair(key(), fresh.token);
  assert.equal((await request(peer, { ...valid, v: 2 })).error, "version");
  assert.equal((await request(peer, { ...valid, allowed: true })).error, "invalid");
  assert.equal(await request(peer, "x".repeat(65536) + "\n"), null);
  const results = await Promise.all([request(peer, valid), request(peer, pair(key(), fresh.token))]);
  assert.equal(results.filter(x => x.ok).length, 1);
  assert.equal(lan.snapshot().invite, null);
  assert.equal(lan.snapshot().devices.length, 1);
});

test("per-phone summary consent, restart, revocation and forget", async t => {
  const { create, dir } = fixture(t);
  const lan = create();
  const peer = await lan.start(host);
  const a = key(), b = key();
  for (const k of [a, b]) {
    const { token } = JSON.parse((await lan.invite()).invite.text);
    assert.deepEqual((await request(peer, pair(k, token))).sessions, []);
    const stored = fs.readFileSync(path.join(dir, "lan.json"), "utf8");
    assert.ok(!stored.includes(k) && !stored.includes(token));
  }
  const [phone] = lan.snapshot().devices;
  const row = { id: "abc", agent: "Codex", project: "demo", title: "处理中", updatedAtMillis: 100 };
  lan.setSessions([{ ...row, body: "private", command: "private" }, { ...row, title: "D:/private" }]);
  assert.equal((await request(peer, sync(a))).allowed, false);
  assert.throws(() => lan.grant(phone.id, "false"));
  lan.grant(phone.id, true);
  assert.deepEqual((await request(peer, sync(a))).sessions, [row]);
  assert.deepEqual((await request(peer, sync(b))).sessions, []);
  assert.equal((await request(peer, { ...sync(a), op: "send" })).error, "invalid");
  await lan.stop();
  const next = create();
  const newPeer = await next.start(host, peer.port);
  assert.equal(newPeer.pin, peer.pin);
  assert.equal((await request(peer, sync(a))).allowed, true);
  assert.deepEqual((await request(peer, sync(a))).sessions, []);
  next.revoke(phone.id);
  assert.equal((await request(peer, sync(a))).error, "revoked");
  assert.ok((await request(peer, { ...sync(b), op: "forget" })).ok);
  assert.equal(next.snapshot().devices.length, 0);
});

test("stop interrupts a pending handshake and closes the listening port", async t => {
  const lan = fixture(t).create();
  const { port } = await lan.start(host);
  const socket = net.connect(port, host);
  await once(socket, "connect");
  const closed = once(socket, "close");
  await lan.stop();
  await closed;
  await assert.rejects(once(net.connect(port, host), "connect"), /ECONNREFUSED/);
});

test("five pairing failures retire only the current invitation", async t => {
  const lan = fixture(t).create();
  const peer = await lan.start(host);
  const { token } = JSON.parse((await lan.invite()).invite.text);
  for (let i = 0; i < 5; i++) {
    const response = await request(peer, pair(key(), key()));
    assert.equal(response.error, i === 4 ? "busy" : "invalid");
  }
  assert.equal(lan.snapshot().invite, null);
  assert.equal((await request(peer, pair(key(), token))).error, "expired");
  const fresh = JSON.parse((await lan.invite()).invite.text);
  assert.ok((await request(peer, pair(key(), fresh.token))).ok);
});

test("presence expires after the last valid sync and never survives restart", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const changes = [];
  const { create } = fixture(t);
  const lan = create(value => changes.push(value));
  const peer = await lan.start(host);
  const { token } = JSON.parse((await lan.invite()).invite.text);
  const phone = key();
  assert.ok((await request(peer, pair(phone, token))).ok);
  const [device] = lan.snapshot().devices;
  assert.equal(device.code, crypto.createHash("sha256").update(phone).digest("hex").slice(0, 12));
  assert.ok(device.online);
  t.mock.timers.tick(9000);
  assert.ok((await request(peer, sync(phone))).ok);
  t.mock.timers.tick(9000);
  assert.equal((await request(peer, sync(key()))).error, "revoked");
  assert.ok(changes.at(-1).devices[0].online);
  t.mock.timers.tick(7001);
  assert.equal(changes.at(-1).devices[0].online, false);
  assert.ok((await request(peer, sync(phone))).ok);
  assert.ok(changes.at(-1).devices[0].online);
  await lan.stop();
  const count = changes.length;
  assert.equal((await lan.start(host)).devices[0].lastSeen, 0);
  await lan.stop();
  t.mock.timers.tick(17000);
  assert.equal(changes.length, count + 2);
  assert.equal((await create().start(host)).devices[0].online, false);
});

test("storage codec wraps every save and decode failure preserves the identity", async t => {
  const { create, dir } = fixture(t);
  const codec = {
    encode: json => Buffer.from(json).toString("base64"),
    decode: raw => Buffer.from(raw, "base64").toString()
  };
  const lan = create(undefined, codec);
  const peer = await lan.start(host);
  const phone = key();
  const { token } = JSON.parse((await lan.invite()).invite.text);
  assert.ok((await request(peer, pair(phone, token))).ok);
  lan.grant(lan.snapshot().devices[0].id, true);
  await lan.stop();
  const file = path.join(dir, "lan.json");
  const raw = fs.readFileSync(file, "utf8");
  assert.equal(raw, codec.encode(codec.decode(raw)));
  const broken = create(undefined, { decode() { throw Error("locked"); } });
  await assert.rejects(broken.start(host), /locked/);
  assert.equal(fs.readFileSync(file, "utf8"), raw);
  const restored = await create(undefined, codec).start(host);
  assert.equal(restored.pin, peer.pin);
  assert.ok(restored.devices[0].allowed);
});

test("activity requires a separate per-device grant and a closed set of values", async t => {
  const lan = fixture(t).create();
  const peer = await lan.start(host);
  const a = key(), b = key();
  for (const phone of [a, b]) {
    const { token } = JSON.parse((await lan.invite()).invite.text);
    assert.ok((await request(peer, pair(phone, token))).ok);
  }
  const [first, second] = lan.snapshot().devices;
  assert.equal(first.activity, false);
  assert.throws(() => lan.activity(first.id, true), /Summary permission/);
  lan.grant(first.id, true);
  lan.grant(second.id, true);
  const valid = ["attention", "interrupted", "running", "done", "idle"];
  const states = [...valid, "approve", { command: "private" }, null, undefined];
  const basic = states.map((_, i) => ({
    id: "row" + i, agent: "Codex", project: "demo", title: "Session", updatedAtMillis: 100
  }));
  lan.setSessions(basic.map((row, i) => ({ ...row, activity: states[i], body: "private" })));
  assert.deepEqual((await request(peer, sync(a))).sessions, basic);
  assert.equal((await request(peer, { ...sync(a), activity: true })).error, "invalid");
  assert.throws(() => lan.activity(first.id, "true"), TypeError);
  assert.equal(lan.activity(first.id, true).devices[0].activity, true);
  assert.deepEqual((await request(peer, sync(a))).sessions,
    basic.map((row, i) => i < valid.length ? { ...row, activity: valid[i] } : row));
  assert.deepEqual((await request(peer, sync(b))).sessions, basic);
  lan.activity(first.id, false);
  assert.deepEqual((await request(peer, sync(a))).sessions, basic);
  lan.activity(first.id, true);
  assert.equal(lan.grant(first.id, false).devices[0].activity, false);
  assert.deepEqual((await request(peer, sync(a))).sessions, []);
  lan.grant(first.id, true);
  assert.deepEqual((await request(peer, sync(a))).sessions, basic);
});

test("legacy summary grants never imply activity, explicit consent survives restart", async t => {
  const { create, dir } = fixture(t);
  const lan = create();
  const peer = await lan.start(host);
  const phone = key();
  const { token } = JSON.parse((await lan.invite()).invite.text);
  assert.ok((await request(peer, pair(phone, token))).ok);
  const { id } = lan.snapshot().devices[0];
  lan.grant(id, true);
  await lan.stop();
  const file = path.join(dir, "lan.json");
  const legacy = JSON.parse(fs.readFileSync(file, "utf8"));
  delete legacy.devices[0].activity;
  fs.writeFileSync(file, JSON.stringify(legacy));
  const restored = create();
  const oldPeer = await restored.start(host);
  const row = { id: "a", agent: "Codex", project: "demo", title: "Session", updatedAtMillis: 100 };
  const active = { ...row, activity: "running" };
  restored.setSessions([active]);
  assert.equal(oldPeer.devices[0].activity, false);
  assert.deepEqual((await request(oldPeer, sync(phone))).sessions, [row]);
  restored.activity(id, true);
  await restored.stop();
  const next = create();
  const nextPeer = await next.start(host);
  next.setSessions([active]);
  assert.equal(nextPeer.devices[0].activity, true);
  assert.deepEqual((await request(nextPeer, sync(phone))).sessions, [active]);
});

async function replyFixture(t) {
  const { create, dir, advance } = fixture(t);
  const lan = create();
  const peer = await lan.start(host);
  const a = key(), b = key();
  for (const phone of [a, b]) {
    const { token } = JSON.parse((await lan.invite()).invite.text);
    assert.ok((await request(peer, pair(phone, token))).ok);
  }
  const [{ id }, second] = lan.snapshot().devices;
  const row = { id: "a", agent: "Codex", project: "demo", title: "Session", updatedAtMillis: 100 };
  const reply = { sessionId: row.id, text: "仅此一条\n\tprivate", truncated: false, updatedAtMillis: 100 };
  lan.setSessions([row]);
  return { lan, peer, a, b, id, second, row, reply, dir, advance };
}

test("single reply is scoped to one phone, immutable, body-free in storage and snapshots", async t => {
  const { lan, peer, a, b, id, second, row, reply, dir } = await replyFixture(t);
  assert.throws(() => lan.shareReply(id, reply));
  lan.grant(id, true);
  lan.grant(second.id, true);
  for (const text of ["", " ", "\u0000bad", "\rbad", "bad\u202e", "\ud800", "😀".repeat(1025)]) {
    assert.throws(() => lan.shareReply(id, { ...reply, text }));
  }
  for (const bad of [{ sessionId: "missing" }, { truncated: 1 }, { updatedAtMillis: -1 }]) {
    assert.throws(() => lan.shareReply(id, { ...reply, ...bad }));
  }
  const candidate = { ...reply, command: "private" };
  const snapshot = lan.shareReply(id, candidate);
  candidate.text = "changed";
  assert.equal(snapshot.devices[0].replySessionId, row.id);
  assert.equal(snapshot.devices[1].replySessionId, null);
  assert.ok(!JSON.stringify(snapshot).includes("private"));
  lan.activity(id, true);
  assert.ok(!fs.readFileSync(path.join(dir, "lan.json"), "utf8").includes("private"));
  assert.deepEqual((await request(peer, sync(a))).reply, { ...reply, expires: snapshot.devices[0].pairedAt + 300000 });
  assert.ok(!JSON.stringify(await request(peer, sync(b))).includes("private"));
  const other = { ...row, id: "b" };
  lan.setSessions([row, other]);
  lan.shareReply(id, { ...reply, sessionId: other.id, text: "new" });
  assert.equal((await request(peer, sync(a))).reply.text, "new");
  lan.setSessions([row]);
  lan.setSessions([row, other]);
  assert.equal((await request(peer, sync(a))).reply, undefined);
  lan.shareReply(id, reply);
  lan.clearReply(id);
  assert.equal((await request(peer, sync(a))).reply, undefined);
  lan.shareReply(id, reply);
  lan.grant(id, false);
  lan.grant(id, true);
  assert.equal((await request(peer, sync(a))).reply, undefined);
});

test("reply expires after five minutes of sync and cannot survive offline or restart", async t => {
  const { lan, peer, a, id, row, reply, advance } = await replyFixture(t);
  lan.grant(id, true);
  lan.shareReply(id, reply);
  for (let i = 1; i <= 20; i++) {
    advance(15000);
    assert.equal(!!(await request(peer, sync(a))).reply, i < 20);
  }
  lan.shareReply(id, reply);
  advance(16000);
  assert.throws(() => lan.shareReply(id, reply));
  assert.equal((await request(peer, sync(a))).reply, undefined);
  lan.shareReply(id, reply);
  await lan.stop();
  assert.equal(lan.snapshot().devices[0].replySessionId, null);
  await lan.start(host, peer.port);
  lan.setSessions([row]);
  assert.equal((await request(peer, sync(a))).reply, undefined);
  lan.shareReply(id, reply);
  lan.revoke(id);
  assert.equal((await request(peer, sync(a))).error, "revoked");
});

test("largest UTF-8 summaries plus a 2048-unit reply stay within the line budget", async t => {
  const { lan, peer, a, id, reply } = await replyFixture(t);
  lan.grant(id, true);
  lan.activity(id, true);
  const rows = Array.from({ length: 64 }, (_, i) => ({
    id: String(i).padStart(64, "a"), title: "中".repeat(120), agent: "中".repeat(64),
    project: "中".repeat(64), updatedAtMillis: Number.MAX_SAFE_INTEGER, activity: "interrupted"
  }));
  lan.setSessions(rows);
  lan.shareReply(id, { ...reply, sessionId: rows[0].id, text: "中".repeat(2048), truncated: true });
  const result = await request(peer, sync(a));
  assert.deepEqual(result.sessions, rows);
  assert.equal(result.reply.text.length, 2048);
  assert.ok(Buffer.byteLength(JSON.stringify(result)) + 1 <= 65536);
});
