"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { createChat } = require("../host/chat");

const denied = { ok: false, error: "denied" };
const status = value => ({ ok: true, status: value });

function fixture(t, claude = false) {
  const profile = fs.mkdtempSync(path.join(__dirname, "isolated-chat-"));
  t.after(() => fs.rmSync(profile, { recursive: true, force: true }));
  const file = path.join(profile, "fixture.jsonl");
  fs.writeFileSync(file, "");
  const rawSessionId = (claude ? "" : "codex:") + "01234567-abcd-4321-9876-abcdefabcdef";
  const session = { id: "internal", rawSessionId, cwd: profile, sourcePid: 11,
    agentId: claude ? "claude-code" : "codex", badge: "done", state: "idle" };
  const sessions = [session];
  const runtime = { ...session, agentPid: 75, transcriptPath: file };
  const devices = ["a", "b"].map(c => ({ id: c.repeat(32), name: "Phone", code: c.repeat(12),
    allowed: true, online: true, chats: {} }));
  const lan = { devices, running: true };
  const approvals = [], confirmations = [], deliveries = [], pages = [];
  let relayEpoch;
  const proof = { thread: rawSessionId };
  const options = {
    profile, readSessions: () => ({ sessions }), getLan: () => lan,
    readRuntime: id => id === session.id ? runtime : sessions.find(s => s.id === id),
    pending: () => approvals,
    confirm: async item => { confirmations.push(item); return true; },
    dispatch({ op, id, sessionId, mode, allowed, epoch }) {
      const device = devices.find(d => d.id === id);
      if (op === "relayHistory") {
        device.relayReads = allowed && mode !== "write" ? [sessionId] : [];
        device.relayWrites = allowed && mode === "write" ? [sessionId] : [];
        relayEpoch = epoch;
      }
      else device.chats[sessionId] = mode;
      chat.reconcile(lan);
    },
    history: {
      resolve: async () => file,
      page: async (target, { before }) => {
        pages.push({ target, before });
        return { messages: [{ text: "private " + pages.length }], before: null };
      },
    },
    delivery: {
      bind: async () => proof,
      send: async (target, peers, token, text, validate) => {
        if (!await validate()) return "failed";
        deliveries.push({ target, token, text });
        return "queued";
      },
    },
  };
  let chat = createChat(options);
  const sessionId = chat.listed({ sessions })[0].id;
  function authorize(mode, relay = false) {
    return chat.authorize({ id: devices[0].id, sessionId, mode, relay }, () => true);
  }
  function request(op = "history", extra = {}) {
    return chat.request({ deviceId: devices[0].id, sessionId, op,
      ...(op === "history" ? {} : { operationId: "1".repeat(32) }),
      ...(op === "send" ? { text: "private prompt" } : {}), ...extra });
  }
  return { options, file, session, runtime, sessions, devices, approvals, confirmations, deliveries,
    pages, proof, authorize, request, restart() { chat = createChat(options); }, reconcile() { chat.reconcile(lan); },
    projectScope(deviceId = devices[0].id) { return chat.projectScope(deviceId, sessionId); },
    get relayEpoch() { return relayEpoch; },
    relay(active, lease, interactive = false) {
      lan.relayReads = active;
      lan.relayWrites = active && interactive;
      Object.assign(devices[0], { relayOnline: active, relayLease: lease, relayInteractive: interactive });
      chat.reconcile(lan);
    } };
}

test("project references require the current direct write grant", async t => {
  const f = fixture(t);
  await f.authorize("read");
  assert.equal(f.projectScope(), null);
  await f.authorize("write");
  const scope = f.projectScope();
  assert.equal(scope.cwd, f.session.cwd);
  assert.equal(scope.valid(), true);
  assert.equal(f.projectScope(f.devices[1].id), null);
  await f.authorize(null);
  await f.authorize("write");
  assert.equal(scope.valid(), false);
  assert.equal(f.projectScope()?.valid(), true);
});

test("host rejects stale relay generations and the original operation can only deliver once", async t => {
  const f = fixture(t);
  const lease = "a".repeat(32);
  const relay = { relay: true, lease };
  f.relay(true, lease);
  await assert.rejects(f.authorize("write", true), /Unavailable/);
  f.relay(true, lease, true);
  await f.authorize("write", true);
  const first = f.relayEpoch;
  assert.match(first, /^[a-f0-9]{32}$/);
  assert.deepEqual(await f.request("send", relay), denied);
  assert.deepEqual(await f.request("send", { ...relay, relayEpoch: first }), { ok: true, status: "queued" });
  await f.authorize("write", true);
  assert.notEqual(f.relayEpoch, first);
  assert.deepEqual(await f.request("send", { ...relay, relayEpoch: first }), denied);
  assert.deepEqual(await f.request("result", { ...relay, relayEpoch: f.relayEpoch }), { ok: true, status: "queued" });
  assert.deepEqual(await f.request("send", { ...relay, relayEpoch: f.relayEpoch }), { ok: true, status: "queued" });
  assert.equal(f.deliveries.length, 1);
  f.relay(false, lease);
  assert.deepEqual(await f.request("result", { ...relay, relayEpoch: f.relayEpoch }), denied);
});

test("host keeps relay history leases independent of local chat even across a late page", async t => {
  const f = fixture(t);
  const lease = "a".repeat(32);
  const relay = { relay: true, lease };
  await f.authorize("read");
  assert.deepEqual(await f.request("history", relay), denied);
  f.relay(true, lease);
  await f.authorize("read", true);
  assert.deepEqual(await f.request("send", relay), denied);
  assert.equal((await f.request("history", relay)).messages.length, 1);
  const gate = Promise.withResolvers();
  f.options.history.page = () => gate.promise;
  const late = f.request("history", relay);
  f.relay(true, "b".repeat(32));
  gate.resolve({ messages: [{ text: "sensitive" }], before: null });
  assert.deepEqual(await late, denied);
  assert.deepEqual(await f.request("history", { relay: true, lease: "b".repeat(32) }), denied);
  assert.equal((await f.request()).ok, true);
});

test("one read grant covers refresh and pagination only for the chosen phone, then expires offline", async t => {
  const f = fixture(t);
  assert.deepEqual(await f.request(), denied);
  await f.authorize("read");
  assert.deepEqual(await f.request("history", { deviceId: f.devices[1].id }), denied);
  assert.deepEqual(await f.request("send"), denied);
  assert.deepEqual(await f.request("result"), denied);
  assert.equal((await f.request()).messages[0].text, "private 1");
  const before = "a".repeat(48);
  assert.equal((await f.request("history", { before })).messages[0].text, "private 2");
  assert.equal(f.pages[1].before, before);
  assert.equal(f.pages[1].target.transcriptPath, f.file);
  assert.equal(f.confirmations.length, 1);
  f.devices[0].online = false;
  f.reconcile();
  f.devices[0].online = true;
  f.reconcile();
  assert.deepEqual(await f.request(), denied);
  assert.equal(f.pages.length, 2);
});

test("revocation discards a history response already in flight", async t => {
  const f = fixture(t);
  const gate = Promise.withResolvers();
  f.options.history.page = () => gate.promise;
  await f.authorize("read");
  const pending = f.request();
  await f.authorize(null);
  gate.resolve({ messages: [{ text: "sensitive" }], before: null });
  assert.deepEqual(await pending, denied);
});

test("revoking while resolving a new grant prevents stale authorization from returning", async t => {
  const f = fixture(t);
  const started = Promise.withResolvers(), gate = Promise.withResolvers();
  f.options.history.resolve = () => { started.resolve(); return gate.promise; };
  const pending = f.authorize("write");
  await started.promise;
  await f.authorize(null);
  gate.resolve(f.file);
  await Promise.allSettled([pending]);
  assert.deepEqual(await f.request(), denied);
  assert.deepEqual(await f.request("send"), denied);
});

test("a change in process identity invalidates the grant even if the old PID reappears", async t => {
  const f = fixture(t);
  await f.authorize("write");
  f.runtime.agentPid++;
  assert.deepEqual(await f.request("send"), denied);
  f.runtime.agentPid--;
  assert.deepEqual(await f.request(), denied);
  assert.equal(f.deliveries.length, 0);
});

test("replacing a transcript at the same path blocks both read and write", async t => {
  const f = fixture(t);
  await f.authorize("write");
  fs.renameSync(f.file, f.file + ".old");
  fs.writeFileSync(f.file, "replacement");
  assert.deepEqual(await f.request(), denied);
  assert.deepEqual(await f.request("send"), denied);
  assert.equal(f.pages.length + f.deliveries.length, 0);
});

test("replacing a transcript while binding a route invalidates the confirmation", async t => {
  const f = fixture(t);
  f.options.delivery.bind = async () => {
    fs.renameSync(f.file, f.file + ".old");
    fs.writeFileSync(f.file, "replacement");
    return f.proof;
  };
  await assert.rejects(f.authorize("write"));
  assert.deepEqual(await f.request(), denied);
  assert.deepEqual(await f.request("send"), denied);
});

test("queued and uncertain operations survive restart without storing prompt or redispatching", async t => {
  const f = fixture(t);
  await f.authorize("write");
  assert.deepEqual(await f.request("send"), status("queued"));
  assert.equal(f.deliveries[0].target.transcriptPath, f.file);
  assert.equal(f.deliveries[0].token, f.proof);
  assert.equal(f.deliveries[0].text, "private prompt");
  assert.deepEqual(await f.request("send"), status("queued"));
  assert.equal(f.deliveries.length, 1);
  const other = { operationId: "2".repeat(32) };
  let attempts = 0;
  f.options.delivery.send = async () => { attempts++; throw Error("uncertain"); };
  assert.deepEqual(await f.request("send", other), status("unknown"));
  f.restart();
  assert.deepEqual(await f.request("result"), denied);
  await f.authorize("write");
  for (const op of ["result", "send"]) {
    assert.deepEqual(await f.request(op), status("queued"));
    assert.deepEqual(await f.request(op, other), status("unknown"));
  }
  assert.equal(attempts, 1);
  const dir = path.join(f.options.profile, "operations");
  assert.deepEqual(fs.readdirSync(dir).map(name => fs.readFileSync(path.join(dir, name), "utf8")).sort(),
    ["queued", "unknown"]);
});

test("pending approvals by either session identifier or event block input", async t => {
  const f = fixture(t);
  await f.authorize("write");
  for (const [i, sessionId] of [f.session.id, f.session.rawSessionId].entries()) {
    f.approvals[0] = { sessionId };
    assert.deepEqual(await f.request("send", { operationId: String(i).repeat(32) }), status("failed"));
  }
  f.approvals.length = 0;
  const blockers = [
    { pendingAttention: true }, { effectiveState: "notification" },
    ...["PermissionRequest", "CodexUserInputRequest", "Elicitation", "Notification"]
      .map(rawEvent => ({ lastEvent: { rawEvent } })),
  ];
  for (const [i, fields] of blockers.entries()) {
    Object.assign(f.session, fields);
    assert.deepEqual(await f.request("send", { operationId: String(i + 2).repeat(32) }),
      status("failed"), JSON.stringify(fields));
    for (const field of Object.keys(fields)) delete f.session[field];
  }
  assert.equal(f.deliveries.length, 0);
});

test("after a native question clears and Stop arrives, other environments do not block sending", async t => {
  const f = fixture(t);
  await f.authorize("write");
  const rawSessionId = f.session.rawSessionId;
  f.approvals.push({ sessionId: f.session.id, isCodexUserInputNotify: true });
  assert.deepEqual(await f.request("send"), status("failed"));
  f.approvals.length = 0;
  f.session.lastEvent = { rawEvent: "Stop" };
  f.approvals.push({ sessionId: f.session.id, res: { writableEnded: true } },
    { sessionId: f.session.id, codexProfileId: "extra" });
  for (const scope of [{ host: "remote" }, { wslDistro: "Ubuntu" }, { agentId: "claude-code" },
    { platform: "wsl" }, { profileId: "other" }, { isCodexNotify: true }]) {
    f.approvals.push({ sessionId: "other", rawSessionId, ...scope });
  }
  assert.deepEqual(await f.request("send", { operationId: "2".repeat(32) }), status("queued"));
  assert.equal(f.deliveries.length, 1);
});

test("missing pending registry fails closed", async t => {
  const f = fixture(t);
  f.options.pending = () => null;
  f.restart();
  await f.authorize("write");
  assert.deepEqual(await f.request("send"), status("failed"));
  assert.equal(f.deliveries.length, 0);
});

test("concurrent send is busy and last validation catches a newly pending approval", async t => {
  const f = fixture(t);
  const started = Promise.withResolvers(), gate = Promise.withResolvers();
  const deliver = f.options.delivery.send;
  f.options.delivery.send = async (...args) => { started.resolve(); await gate.promise; return deliver(...args); };
  await f.authorize("write");
  const pending = f.request("send");
  await started.promise;
  assert.deepEqual(await f.request("send", { operationId: "2".repeat(32) }), { ok: false, error: "busy" });
  f.approvals.push({ sessionId: f.session.id });
  gate.resolve();
  assert.deepEqual(await pending, status("failed"));
  assert.equal(f.deliveries.length, 0);
});

test("Claude requires an idle, completed session with unique process and route proof", async t => {
  const f = fixture(t, true);
  const bind = f.options.delivery.bind;
  f.options.delivery.bind = async () => null;
  await assert.rejects(f.authorize("write"));
  assert.deepEqual(await f.request("send"), denied);
  f.options.delivery.bind = bind;
  await f.authorize("write");
  f.runtime.state = "working";
  assert.deepEqual(await f.request("send"), status("failed"));
  f.runtime.state = "idle";
  f.sessions.push({ ...f.session, id: "other", agentPid: f.runtime.agentPid });
  assert.deepEqual(await f.request("send", { operationId: "2".repeat(32) }), status("failed"));
  f.sessions.pop();
  assert.deepEqual(await f.request("send", { operationId: "3".repeat(32) }), status("queued"));
  assert.equal(f.deliveries.length, 1);
});

test("revoking after a send starts still blocks input at the delivery boundary", async t => {
  const f = fixture(t);
  const started = Promise.withResolvers(), gate = Promise.withResolvers();
  const deliver = f.options.delivery.send;
  f.options.delivery.send = async (...args) => { started.resolve(); await gate.promise; return deliver(...args); };
  await f.authorize("write");
  const pending = f.request("send");
  await started.promise;
  await f.authorize(null);
  gate.resolve();
  const response = await pending;
  assert.notEqual(response.status, "queued");
  assert.deepEqual(await f.request("result"), denied);
  assert.equal(f.deliveries.length, 0);
});

test("a pending approval with a scoped internal key still blocks its raw thread", async t => {
  const f = fixture(t);
  await f.authorize("write");
  f.approvals.push({ sessionId: "local-scoped", rawSessionId: f.session.rawSessionId.slice(6) });
  assert.deepEqual(await f.request("send"), status("failed"));
  assert.equal(f.deliveries.length, 0);
});
