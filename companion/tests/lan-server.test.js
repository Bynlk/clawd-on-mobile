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
const { createChat } = require("../host/chat");
const { summaries: hostSummaries } = require("../host/mobile");

const host = "127.0.0.1";
const key = () => crypto.randomBytes(32).toString("hex");
const pair = (key, token) => ({ v: 1, op: "pair", name: "测试手机", key, token });
const sync = key => ({ v: 1, op: "sync", key });

test("paired same-title desktops route and reconcile sends independently over TLS", async t => {
  async function desktop() {
    const { create, dir } = fixture(t);
    const file = path.join(dir, "synthetic.jsonl");
    fs.writeFileSync(file, "");
    const runtime = {
      id: "internal", rawSessionId: "codex:01234567-abcd-4321-9876-abcdefabcdef",
      title: "Review", cwd: "/synthetic/Atlas", agentId: "codex", sourcePid: 11, agentPid: 75,
      transcriptPath: file, badge: "done", state: "idle",
    };
    const calls = [];
    let beforeDelivery;
    let chat;
    const lan = create(snapshot => chat?.reconcile(snapshot), undefined, command => chat.request(command));
    chat = createChat({
      profile: dir, readSessions: () => ({ sessions: [runtime] }), readRuntime: () => runtime,
      getLan: () => lan.snapshot(), pending: () => [], confirm: async () => true,
      history: { resolve: async () => file },
      dispatch: ({ id, sessionId, mode }) => lan.chat(id, sessionId, mode),
      delivery: {
        bind: async () => ({ thread: runtime.rawSessionId }),
        send: async (target, _peers, _token, text, validate) => {
          await beforeDelivery?.();
          if (!await validate()) return "failed";
          assert.equal(target.transcriptPath, file);
          calls.push(text);
          return "queued";
        },
      },
    });
    const peer = await lan.start(host);
    const phoneKey = key();
    const { token } = JSON.parse((await lan.invite()).invite.text);
    assert.equal((await request(peer, pair(phoneKey, token))).ok, true);
    const { id } = lan.snapshot().devices[0];
    lan.grant(id, true);
    const [row] = chat.listed({ sessions: [runtime] });
    lan.setSessions(hostSummaries({ sessions: [runtime] }));
    const authorize = () => chat.authorize({ id, sessionId: row.id, mode: "write" }, () => true);
    await authorize();
    const send = (operationId, chatEpoch, op = "send", discard = false) => request(peer, {
      ...sync(phoneKey), op, sessionId: row.id, operationId, chatEpoch,
      ...(op === "send" ? { text: "Synthetic user message" } : {}),
    }, discard);
    const epoch = async () => (await request(peer, sync(phoneKey))).sessions[0].chatEpoch;
    return { calls, peer, row, send, epoch, authorize, revoke: () => chat.authorize({ id, sessionId: row.id, mode: null }),
      intercept: callback => { beforeDelivery = callback; } };
  }
  const a = await desktop();
  const b = await desktop();
  assert.deepEqual(a.row, b.row);
  assert.notEqual(a.peer.pin, b.peer.pin);
  const old = await b.epoch();
  const id = key().slice(0, 32);
  // The TLS client discards the first receipt before reconciling on a new connection.
  assert.equal(await b.send(id, old, "send", true), null);
  t.diagnostic("01 selected=B submit=opX receipt=discarded");
  assert.equal((await b.send(id, old, "result")).status, "queued");
  t.diagnostic("02 target=B query=opX receipt=queued");
  assert.equal((await b.send(id, old)).status, "queued");
  assert.deepEqual(b.calls, ["Synthetic user message"]);
  assert.deepEqual(a.calls, []);
  t.diagnostic("03 target=B resubmit=opX deduplicated delivered_A=0 delivered_B=1");
  b.intercept(() => b.revoke());
  assert.equal((await b.send(key().slice(0, 32), old)).status, "unknown");
  assert.equal((await b.send(id, old, "result")).error, "denied");
  assert.equal(b.calls.length, 1);
  assert.equal((await a.send(key().slice(0, 32), await a.epoch())).status, "queued");
  assert.deepEqual(a.calls, ["Synthetic user message"]);
  t.diagnostic("04 revoked=B in_flight=unknown query=opX denied delivered_B=1 delivered_A=1");
  b.intercept(undefined);
  await b.authorize();
  const fresh = await b.epoch();
  assert.match(fresh, /^[a-f0-9]{32}$/);
  assert.notEqual(fresh, old);
  assert.equal((await b.send(key().slice(0, 32), old)).error, "denied");
  assert.equal(b.calls.length, 1);
  assert.equal((await b.send(key().slice(0, 32), fresh)).status, "queued");
  assert.deepEqual(b.calls, ["Synthetic user message", "Synthetic user message"]);
  t.diagnostic("05 reauthorized=B old_epoch=denied fresh_epoch=queued delivered_B=2 delivered_A=1");
});

function fixture(t) {
  const base = path.join(__dirname, "../.work");
  fs.mkdirSync(base, { recursive: true });
  const dir = fs.mkdtempSync(path.join(base, "lan-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  let time = Date.now();
  function create(onChange, codec, requestChat, requestPet, requestNoticeState, requestQuestion) {
    const server = createLan({ dir, codec, onChange, requestChat, requestPet, requestNoticeState, requestQuestion,
      allowLoopback: true, now: () => time });
    t.after(() => server.stop());
    return server;
  }
  return { create, dir, advance: (ms = 120001) => { time += ms; } };
}

async function request({ host, port, pin }, message, discard = false) {
  const socket = tls.connect({ host, port, rejectUnauthorized: false });
  try {
    socket.setTimeout(3000, () => socket.destroy(Error("timeout")));
    await once(socket, "secureConnect");
    assert.equal(crypto.createHash("sha256").update(socket.getPeerCertificate().raw).digest("hex"), pin, "bad pin");
    socket.write(typeof message === "string" ? message : JSON.stringify(message) + "\n");
    let data = "";
    socket.setEncoding("utf8");
    for await (const chunk of socket) if (!discard) data += chunk;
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

async function replyFixture(t, requestChat, requestPet, requestNoticeState, requestQuestion) {
  const { create, dir, advance } = fixture(t);
  const lan = create(undefined, undefined, requestChat, requestPet, requestNoticeState, requestQuestion);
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

test("pinned LAN carries only scoped question cards and a bounded decision index", async t => {
  const requests = [];
  const requestId = "a".repeat(32);
  const card = { id: requestId, sessionId: "f".repeat(64), question: "Choose", options: [
    { label: "A" }, { label: "B", description: "Second choice" },
  ] };
  const { lan, peer, a, b, id, second } = await replyFixture(t, undefined, undefined, undefined, command => {
    requests.push(command);
    if (command.deviceId !== id) return { ok: true, items: [] };
    if (command.op === "questions") return { ok: true, items: [{ ...card, hidden: "private" }] };
    return { ok: true, status: "accepted" };
  });
  const list = key => request(peer, { v: 1, op: "questions", key });
  const answer = (key, choice) => request(peer, { v: 1, op: "answerQuestion", key, requestId, choice });
  assert.equal((await list(a)).error, "denied");
  lan.grant(id, true);
  lan.grant(second.id, true);
  assert.deepEqual((await list(a)).items, [card]);
  assert.deepEqual((await list(b)).items, []);
  assert.equal((await answer(a, 8)).error, "invalid");
  assert.equal((await answer(a, 1)).status, "accepted");
  assert.deepEqual(requests, [{ op: "questions", deviceId: id }, { op: "questions", deviceId: second.id },
    { op: "answerQuestion", deviceId: id, requestId, choice: 1 }]);
  lan.grant(id, false);
  assert.equal((await answer(a, 1)).error, "denied");
  assert.equal(requests.length, 3);
});

test("file-read approval protocol exposes only the reviewed operation and relative path", async t => {
  const requestId = "b".repeat(32);
  const sessionId = "e".repeat(64);
  let documentPath = "src/report.md";
  const calls = [];
  const { lan, peer, a, id } = await replyFixture(t, undefined, undefined, undefined, command => {
    calls.push(command);
    if (command.op === "readApprovals") return { ok: true, items: [
      { id: requestId, sessionId, tool: "Read", path: documentPath, fileContents: "hidden" },
    ] };
    return { ok: true, status: "accepted" };
  });
  const list = () => request(peer, { v: 1, op: "readApprovals", key: a });
  const answer = choice => request(peer, { v: 1, op: "answerReadApproval", key: a, requestId, choice });
  assert.equal((await list()).error, "denied");
  lan.grant(id, true);
  assert.deepEqual((await list()).items, [{ id: requestId, sessionId, tool: "Read", path: "src/report.md" }]);
  assert.equal((await answer(2)).error, "invalid");
  assert.equal((await answer(1)).status, "accepted");
  documentPath = "../escape";
  assert.equal((await list()).error, "unavailable");
  lan.revoke(id);
  assert.equal((await answer(0)).error, "revoked");
  assert.deepEqual(calls.map(command => command.op), ["readApprovals", "answerReadApproval", "readApprovals"]);
});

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
  lan.clearReply(id);
  for (const row of rows) lan.chat(id, row.id, "write");
  const full = await request(peer, sync(a));
  assert.equal(full.sessions.length, rows.length);
  assert.equal(new Set(full.sessions.map(r => r.chatEpoch)).size, rows.length);
  assert.ok(Buffer.byteLength(JSON.stringify(full)) + 1 <= 65536);
});

test("chat grants bind the phone and session, strip credentials and restrict writes", async t => {
  const calls = [];
  const before = key().slice(0, 48);
  const message = { id: key().slice(0, 32), role: "assistant", text: "private", at: 1, truncated: false };
  const { lan, peer, a, b, id, second, row, dir } = await replyFixture(t, async command => {
    calls.push(command);
    return command.op === "history"
      ? { ok: true, before, messages: [{ ...message, path: "private path" }], secret: "private key" }
      : { ok: true, status: "queued", secret: "private key" };
  });
  const history = { ...sync(a), op: "history", sessionId: row.id };
  const operationId = key().slice(0, 32);
  const result = { ...history, op: "result", operationId };
  const send = { ...result, op: "send", text: "继续\n再检查一次" };
  assert.throws(() => lan.chat(id, row.id, "read"));
  lan.grant(id, true);
  lan.grant(second.id, true);
  assert.throws(() => lan.chat(id, "missing", "write"));
  assert.throws(() => lan.chat(id, row.id, true));
  assert.equal((await request(peer, history)).error, "denied");
  lan.setSessions([row, { ...row, id: "b", chat: "write" }]);
  lan.chat(id, row.id, "read");
  assert.deepEqual(lan.snapshot().devices[0].chats, { a: "read" });
  assert.deepEqual((await request(peer, sync(a))).sessions.map(r => r.chat), ["read", undefined]);
  assert.equal((await request(peer, sync(b))).sessions[0].chat, undefined);
  for (const req of [{ ...history, key: b }, { ...history, sessionId: "b" }, result, send]) {
    assert.equal((await request(peer, req)).error, "denied");
  }
  for (const req of [{ ...history, deviceId: id }, { ...history, before: "../file" },
    { ...send, text: "x".repeat(4001) }, { ...send, text: "\u0000" }, { ...result, operationId: "bad" }]) {
    assert.equal((await request(peer, req)).error, "invalid");
  }
  assert.deepEqual(calls, []);
  assert.deepEqual(await request(peer, history), { v: 1, ok: true, messages: [message], before });
  assert.deepEqual(await request(peer, { ...history, before }), { v: 1, ok: true, messages: [message], before });
  lan.chat(id, row.id, "write");
  for (const req of [send, result]) {
    assert.deepEqual(await request(peer, req), { v: 1, ok: true, status: "queued" });
  }
  assert.deepEqual(calls, [history, { ...history, before }, send, result].map(({ key, v, ...req }) => ({ ...req, deviceId: id })));
  lan.activity(id, true);
  const stored = fs.readFileSync(path.join(dir, "lan.json"), "utf8");
  assert.doesNotMatch(stored, /chats|private|继续/);
  assert.doesNotMatch(JSON.stringify(lan.snapshot()), /private|继续/);
  lan.chat(id, row.id, null);
  assert.equal((await request(peer, history)).error, "denied");
});

test("chatEpoch is stable per live grant, scoped to each phone and session, and never a credential", async t => {
  const { lan, peer, a, b, id, second, row, dir } = await replyFixture(t);
  const rows = [{ ...row, chat: "write", chatEpoch: "0".repeat(32) }, { ...row, id: "b" }];
  const read = async phone => (await request(peer, sync(phone))).sessions;
  lan.grant(id, true);
  lan.grant(second.id, true);
  lan.setSessions(rows);
  lan.chat(id, row.id, "write");
  const [first, hidden] = await read(a);
  assert.match(first.chatEpoch, /^[a-f0-9]{32}$/);
  assert.notEqual(first.chatEpoch, rows[0].chatEpoch);
  for (const item of [hidden, ...await read(b)]) {
    assert.equal(Object.hasOwn(item, "chat"), false);
    assert.equal(Object.hasOwn(item, "chatEpoch"), false);
  }
  assert.equal((await request(peer, { ...sync(b), op: "history", sessionId: row.id,
    chatEpoch: first.chatEpoch })).error, "denied");
  lan.setSessions(rows.map(item => ({ ...item, updatedAtMillis: 200 })));
  lan.chat(id, "b", "read");
  lan.chat(second.id, row.id, "write");
  const [same, other] = await read(a);
  const [phoneB] = await read(b);
  assert.equal(same.chatEpoch, first.chatEpoch);
  assert.match(other.chatEpoch, /^[a-f0-9]{32}$/);
  assert.match(phoneB.chatEpoch, /^[a-f0-9]{32}$/);
  assert.equal(new Set([first.chatEpoch, other.chatEpoch, phoneB.chatEpoch]).size, 3);
  lan.chat(id, row.id, null);
  lan.chat(id, row.id, "write"); // No intervening sync sees the withdrawal.
  const [fresh, unchanged] = await read(a);
  assert.match(fresh.chatEpoch, /^[a-f0-9]{32}$/);
  assert.notEqual(fresh.chatEpoch, first.chatEpoch);
  assert.equal(unchanged.chatEpoch, other.chatEpoch);
  assert.equal((await read(b))[0].chatEpoch, phoneB.chatEpoch);
  lan.chat(id, row.id, "write");
  const repeated = (await read(a))[0].chatEpoch;
  assert.notEqual(repeated, fresh.chatEpoch);
  lan.chat(id, row.id, "read");
  assert.notEqual((await read(a))[0].chatEpoch, repeated);
  lan.chat(id, row.id, null);
  assert.equal(Object.hasOwn((await read(a))[0], "chatEpoch"), false);
  lan.activity(id, true);
  assert.doesNotMatch(JSON.stringify(lan.snapshot()), /chatEpoch/);
  assert.doesNotMatch(fs.readFileSync(path.join(dir, "lan.json"), "utf8"), /chatEpoch/);
});

test("delayed history, send and result require the current epoch when supplied; legacy requests still work", async t => {
  const calls = [];
  const { lan, peer, a, id, row } = await replyFixture(t, async command => {
    calls.push(command);
    return command.op === "history" ? { ok: true, messages: [], before: null } : { ok: true, status: "queued" };
  });
  lan.grant(id, true);
  lan.chat(id, row.id, "write");
  const old = (await request(peer, sync(a))).sessions[0].chatEpoch;
  const history = { ...sync(a), op: "history", sessionId: row.id };
  const result = { ...history, op: "result", operationId: key().slice(0, 32) };
  const requests = [history, { ...result, op: "send", text: "test" }, result];
  lan.chat(id, row.id, null);
  lan.chat(id, row.id, "write");
  const current = (await request(peer, sync(a))).sessions[0].chatEpoch;
  assert.notEqual(old, current);
  for (const req of requests) {
    assert.equal((await request(peer, { ...req, chatEpoch: old })).error, "denied");
    for (const chatEpoch of [null, false, 1, [current], {}, "", "A".repeat(32), "f".repeat(31), "f".repeat(33)]) {
      assert.equal((await request(peer, { ...req, chatEpoch })).error, "invalid");
    }
    assert.equal((await request(peer, { ...req, chatEpoch: current, extra: true })).error, "invalid");
  }
  assert.deepEqual(calls, []);
  for (const req of requests) {
    assert.equal((await request(peer, { ...req, chatEpoch: current })).ok, true);
    assert.equal((await request(peer, req)).ok, true);
  }
  const before = key().slice(0, 48);
  assert.equal((await request(peer, { ...history, before, chatEpoch: current })).ok, true);
  assert.equal((await request(peer, { ...history, before: null, chatEpoch: current })).ok, true);
  assert.deepEqual(calls.map(c => c.op), ["history", "history", "send", "send", "result", "result", "history", "history"]);
  assert.equal(calls[6].before, before);
  assert.ok(calls.every(c => !Object.hasOwn(c, "chatEpoch")));
});

test("tool activities are opt-in, scrubbed and scoped to the current chat grant", async t => {
  const event = { id: "f".repeat(32), kind: "read", at: 100 };
  let activity = [{ ...event, toolName: "private tool", input: "private input" }];
  const { lan, peer, a, b, id, second, row } = await replyFixture(t, command => ({
    ok: true, messages: [], before: null, ...(command.includeActivity ? { activity } : {}),
  }));
  lan.grant(id, true);
  lan.grant(second.id, true);
  lan.chat(id, row.id, "read");
  const chatEpoch = (await request(peer, sync(a))).sessions[0].chatEpoch;
  const history = { ...sync(a), op: "history", sessionId: row.id, chatEpoch };
  const expanded = { ...history, activity: true };
  assert.equal(Object.hasOwn(await request(peer, history), "activity"), false);
  assert.deepEqual((await request(peer, expanded)).activity, [event]);
  assert.equal((await request(peer, { ...expanded, key: b })).error, "denied");
  assert.equal((await request(peer, { ...expanded, activity: false })).error, "invalid");
  activity = undefined;
  assert.equal((await request(peer, expanded)).error, "invalid");
  activity = [{ ...event, kind: "unrecognized" }];
  assert.equal((await request(peer, expanded)).error, "unavailable");
  lan.chat(id, row.id, null);
  assert.equal((await request(peer, expanded)).error, "denied");
});

test("summary removal, target loss, stale sync, restart and unpair invalidate chat", async t => {
  const { lan, peer, a, id, row, advance } = await replyFixture(t);
  const history = { ...sync(a), op: "history", sessionId: row.id };
  lan.grant(id, true);
  for (const reset of [
    () => { lan.grant(id, false); lan.grant(id, true); },
    () => { lan.setSessions([]); lan.setSessions([row]); },
    () => { advance(16000); assert.throws(() => lan.chat(id, row.id, "read")); },
    async () => { await lan.stop(); await lan.start(host, peer.port); lan.setSessions([row]); }
  ]) {
    lan.chat(id, row.id, "write");
    await reset();
    assert.deepEqual((await request(peer, sync(a))).sessions, [row]);
    assert.deepEqual(lan.snapshot().devices[0].chats, {});
    assert.equal((await request(peer, history)).error, "denied");
  }
  lan.chat(id, row.id, "write");
  lan.revoke(id);
  assert.equal((await request(peer, history)).error, "revoked");
});

test("slow chat keeps sync responsive, limits concurrency and drops replies across a regrant", async t => {
  const started = Promise.withResolvers();
  const finish = Promise.withResolvers();
  let calls = 0;
  const { lan, peer, a, id, row } = await replyFixture(t, () => {
    if (++calls === 2) started.resolve();
    return finish.promise;
  });
  lan.grant(id, true);
  lan.chat(id, row.id, "read");
  const history = { ...sync(a), op: "history", sessionId: row.id };
  const pending = Promise.all([request(peer, history), request(peer, history)]);
  await started.promise;
  assert.equal((await request(peer, history)).error, "busy");
  assert.equal((await request(peer, sync(a))).sessions[0].chat, "read");
  lan.chat(id, row.id, null);
  lan.chat(id, row.id, "read");
  finish.resolve({ ok: true, messages: [], before: null });
  assert.deepEqual((await pending).map(r => r.error), ["denied", "denied"]);
  assert.equal(calls, 2);
});

test("withdrawal after dispatch cannot establish that a send failed", async t => {
  const started = Promise.withResolvers(), reply = Promise.withResolvers();
  let calls = 0;
  const { lan, peer, a, id, row } = await replyFixture(t, () => {
    calls++;
    started.resolve();
    return reply.promise;
  });
  lan.grant(id, true);
  lan.chat(id, row.id, "write");
  const pending = request(peer, { ...sync(a), op: "send", sessionId: row.id, operationId: key().slice(0, 32), text: "test" });
  await started.promise;
  lan.chat(id, row.id, null);
  reply.resolve({ ok: true, status: "queued" });
  assert.deepEqual(await pending, { v: 1, ok: true, status: "unknown" });
  assert.equal(calls, 1);
});

test("a timed out send is unknown and never retried", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const started = Promise.withResolvers();
  let calls = 0;
  const { lan, peer, a, id, row } = await replyFixture(t, (_, signal) => {
    calls++;
    started.resolve(signal);
    return new Promise(() => {});
  });
  lan.grant(id, true);
  lan.chat(id, row.id, "write");
  const pending = request(peer, { ...sync(a), op: "send", sessionId: row.id, operationId: key().slice(0, 32), text: "test" });
  const signal = await started.promise;
  t.mock.timers.tick(7001);
  assert.deepEqual(await pending, { v: 1, ok: true, status: "unknown" });
  assert.ok(signal.aborted);
  assert.equal(calls, 1);
});

test("plugin correlates host replies while allowing controls and ignoring unknown requests", async t => {
  const sdk = require("../sdk/lifecycle");
  const plugin = require("../plugins/android/lan");
  let handle, rpc, pet;
  t.mock.method(sdk, "serve", handler => { handle = handler; });
  const chat = t.mock.fn(), retrySave = t.mock.fn();
  t.mock.method(plugin, "createLan", options => {
    rpc = options.requestChat;
    pet = options.requestPet;
    return { start() {}, chat, retrySave };
  });
  const entry = require.resolve("../plugins/android/index");
  const previous = process.argv[2];
  t.after(() => {
    delete require.cache[entry];
    if (previous === undefined) process.argv.length = 2;
    else process.argv[2] = previous;
  });
  process.argv[2] = __dirname;
  require(entry);
  const send = t.mock.fn();
  const control = async (op, fields) => {
    assert.equal(handle({ type: "android:control", op, ...fields }, send), true);
    await new Promise(resolve => setImmediate(resolve));
  };
  await control("start", { profileKey: key() });
  await control("retrySave");
  assert.equal(retrySave.mock.callCount(), 1);
  const signal = new AbortController().signal;
  const first = rpc({ op: "history" }, signal);
  const second = rpc({ op: "send" }, signal);
  const [a, b] = send.mock.calls.map(c => c.arguments[0]);
  assert.equal(a.type, "android:request");
  assert.match(a.requestId, /^[0-9a-f]{32}$/);
  assert.notEqual(a.requestId, b.requestId);
  await control("chat", { id: "a", sessionId: "s", mode: "read" });
  assert.deepEqual(chat.mock.calls[0].arguments, ["a", "s", "read"]);
  await control("response", { requestId: "missing", response: {} });
  await control("response", { requestId: b.requestId, response: { ok: false, error: "busy" } });
  await control("response", { requestId: a.requestId, response: { ok: true, messages: [] } });
  assert.deepEqual(await first, { ok: true, messages: [] });
  assert.deepEqual(await second, { ok: false, error: "busy" });
  assert.equal(send.mock.callCount(), 2);
  const readPet = pet("device", signal);
  const message = send.mock.calls[2].arguments[0];
  assert.deepEqual(message.request, { op: "pet", deviceId: "device" });
  await control("response", { requestId: message.requestId, response: { ok: true, state: "working" } });
  assert.deepEqual(await readPet, { ok: true, state: "working" });
});

for (const action of ["grant", "revoke", "activity"]) {
  test(action + " reduction survives failed replacement in memory, retry persists it across restart", async t => {
    const { lan, peer, a, b, id, second, row, reply, dir } = await replyFixture(t);
    lan.setSessions([{ ...row, activity: "running" }]);
    for (const phone of [id, second.id]) {
      lan.grant(phone, true);
      lan.activity(phone, true);
      lan.chat(phone, row.id, "write");
      lan.shareReply(phone, reply);
    }
    const replace = fs.renameSync;
    const failure = t.mock.method(fs, "renameSync", (src, dest) => {
      if (dest === path.join(dir, "lan.json")) throw Error("replacement failed");
      return replace(src, dest);
    });
    assert.throws(() => lan[action](id, false), /replacement failed/);
    assert.throws(() => lan.retrySave(), /replacement failed/);
    assert.equal(lan.snapshot().unsavedRevocation, true);
    for (let i = 0; i < 2; i++) {
      const result = await request(peer, sync(a));
      if (action === "revoke") assert.equal(result.error, "revoked");
      else if (action === "grant") {
        assert.deepEqual(result.sessions, []);
        assert.equal(result.reply, undefined);
        assert.equal(result.allowed, false);
        assert.deepEqual(lan.snapshot().devices[0].chats, {});
      } else {
        assert.equal(result.sessions[0].activity, undefined);
        assert.equal(result.sessions[0].chat, "write");
      }
      const other = await request(peer, sync(b));
      assert.equal(other.sessions[0].activity, "running");
      assert.equal(other.sessions[0].chat, "write");
      assert.equal(other.reply.text, reply.text);
      assert.equal(lan.snapshot().unsavedRevocation, true);
    }
    failure.mock.restore();
    await lan.stop();
    const reopened = await lan.start(host);
    assert.equal(reopened.unsavedRevocation, true);
    assert.equal(reopened.devices[0].id === id && reopened.devices[0].activity, false);
    await lan.stop();
    // A new plugin process can only recover the last successful disk image.
    const probe = createLan({ dir, allowLoopback: true });
    t.after(() => probe.stop());
    const before = await probe.start(host);
    assert.equal(before.devices.find(d => d.id === id).activity, true);
    await probe.stop();
    assert.equal(lan.retrySave().unsavedRevocation, false);
    const restored = createLan({ dir, allowLoopback: true });
    t.after(() => restored.stop());
    const after = await restored.start(host);
    const target = after.devices.find(d => d.id === id);
    if (action === "revoke") assert.equal(target, undefined);
    else {
      assert.equal(target.allowed, action === "activity");
      assert.equal(target.activity, false);
    }
    assert.equal(after.devices.find(d => d.id === second.id).allowed, true);
  });
}

test("pet TLS requests require both grants, return only a state, and never extend chat presence", async t => {
  let state = "working";
  const calls = [];
  const { lan, peer, a, b, id, row, reply, advance } = await replyFixture(t, undefined, deviceId => {
    calls.push(deviceId);
    return { ok: true, state, text: "secret", sessionId: "private", reply };
  });
  const pet = { ...sync(a), op: "pet" };
  const poll = fields => request(peer, { ...pet, ...fields });
  assert.equal((await poll({ key: key() })).error, "revoked");
  assert.equal((await poll()).error, "denied");
  lan.grant(id, true);
  assert.equal((await poll()).error, "denied");
  lan.activity(id, true);
  assert.equal((await poll({ key: b })).error, "denied");
  assert.equal((await poll({ sessionId: row.id })).error, "invalid");
  assert.deepEqual(calls, []);
  lan.chat(id, row.id, "write");
  lan.shareReply(id, reply);
  const original = lan.snapshot().devices[0].lastSeen;
  advance(15000);
  for (state of ["working", "idle", "thinking", "juggling", "sweeping", "carrying", "notification", "error", "attention"]) {
    assert.deepEqual(await poll(), { v: 1, ok: true, state });
  }
  assert.equal(lan.snapshot().devices[0].lastSeen, original);
  advance(1000);
  assert.deepEqual(await poll(), { v: 1, ok: true, state });
  const device = lan.snapshot().devices[0];
  assert.equal(device.online, false);
  assert.equal(device.replySessionId, null);
  assert.deepEqual(device.chats, {});
  assert.equal((await request(peer, { ...sync(a), op: "history", sessionId: row.id })).error, "offline");
  state = "private command";
  assert.deepEqual(await poll(), { v: 1, ok: true, state: "idle" });
  assert.ok(calls.every(value => value === id));
  lan.activity(id, false);
  assert.equal((await poll()).error, "denied");
  lan.activity(id, true);
  lan.grant(id, false);
  assert.equal((await poll()).error, "denied");
  lan.revoke(id);
  assert.equal((await poll()).error, "revoked");
});

test("pet suppresses delayed results after revoke and regrant, and forgets unavailable host state", async t => {
  const started = Promise.withResolvers(), gate = Promise.withResolvers();
  let fail = false;
  const { lan, peer, id, a } = await replyFixture(t, undefined, () => {
    if (fail) throw Error("unavailable");
    started.resolve();
    return gate.promise;
  });
  lan.grant(id, true);
  lan.activity(id, true);
  const poll = () => request(peer, { ...sync(a), op: "pet" });
  const waiting = poll();
  await started.promise;
  lan.activity(id, false);
  lan.activity(id, true);
  gate.resolve({ ok: true, state: "thinking" });
  assert.equal((await waiting).error, "denied");
  fail = true;
  assert.deepEqual(await poll(), { v: 1, ok: true, state: "idle" });
});

test("notice state has its own narrow fields, grant epoch and no presence side effects", async t => {
  let items = [{ id: "a", activity: "attention", title: "private", chatEpoch: "secret" }];
  const { lan, peer, a, b, id, row, advance, reply } = await replyFixture(t, undefined, undefined,
    () => ({ ok: true, items, reply }));
  const poll = (phone = a, endpoint = peer) => request(endpoint, { ...sync(phone), op: "noticeState" });
  assert.equal((await poll()).error, "denied");
  lan.grant(id, true);
  assert.equal((await poll()).error, "denied");
  lan.activity(id, true);
  assert.equal((await poll(b)).error, "denied");
  lan.chat(id, row.id, "write");
  lan.shareReply(id, reply);
  const original = lan.snapshot().devices[0].lastSeen;
  advance(15000);
  const first = await poll();
  assert.match(first.epoch, /^[a-f0-9]{32}$/);
  assert.deepEqual(first, { v: 1, ok: true, epoch: first.epoch, items: [{ id: "a", activity: "attention" }] });
  assert.deepEqual(await poll(), first);
  assert.equal(lan.snapshot().devices[0].lastSeen, original);
  advance(1000);
  assert.deepEqual(await poll(), first);
  const current = lan.snapshot().devices[0];
  assert.equal(current.online, false);
  assert.equal(current.replySessionId, null);
  assert.deepEqual(current.chats, {});
  assert.equal((await request(peer, { ...sync(a), op: "history", sessionId: row.id })).error, "offline");
  items = [items[0], items[0]];
  assert.equal((await poll()).error, "unavailable");
  items = [{ id: "a", activity: "unknown" }];
  assert.equal((await poll()).error, "unavailable");
  items = [];
  const restarted = await lan.start(host);
  const resumed = await poll(a, restarted);
  assert.notEqual(resumed.epoch, first.epoch);
  assert.deepEqual(resumed.items, []);
});

test("a late notice state cannot follow revoke and regrant into a new epoch", async t => {
  const started = Promise.withResolvers();
  const gate = Promise.withResolvers();
  let wait = false;
  const { lan, peer, a, id } = await replyFixture(t, undefined, undefined, () => {
    if (!wait) return { ok: true, items: [{ id: "a", activity: "running" }] };
    started.resolve();
    return gate.promise;
  });
  const poll = () => request(peer, { ...sync(a), op: "noticeState" });
  lan.grant(id, true);
  lan.activity(id, true);
  const original = await poll();
  wait = true;
  const old = poll();
  await started.promise;
  lan.activity(id, false);
  lan.activity(id, true);
  gate.resolve({ ok: true, items: [{ id: "a", activity: "attention" }] });
  assert.equal((await old).error, "denied");
  wait = false;
  assert.notEqual((await poll()).epoch, original.epoch);
});

test("pet host timeout aborts its IPC request and returns idle without replaying the prior result", async t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const started = Promise.withResolvers();
  let count = 0;
  const { lan, peer, id, a } = await replyFixture(t, undefined, (_, signal) => {
    if (++count === 1) return { ok: true, state: "juggling" };
    started.resolve(signal);
    return new Promise(() => {});
  });
  lan.grant(id, true);
  lan.activity(id, true);
  const poll = () => request(peer, { ...sync(a), op: "pet" });
  assert.deepEqual(await poll(), { v: 1, ok: true, state: "juggling" });
  const waiting = poll();
  const signal = await started.promise;
  t.mock.timers.tick(2001);
  assert.deepEqual(await waiting, { v: 1, ok: true, state: "idle" });
  assert.equal(signal.aborted, true);
  assert.equal(count, 2);
});
