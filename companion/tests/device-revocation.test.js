"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { compileFunction } = require("node:vm");
const { pathToFileURL } = require("node:url");
const mobile = require("../host/mobile");

// Mirror the packaged module paths in memory. No Electron, network or user profile.
function fixture(t) {
  const root = path.join(__dirname, "../host");
  const source = fs.readFileSync(path.join(root, "main.js"), "utf8");
  const mod = { exports: {} };
  compileFunction(source, ["require", "module", "__dirname"])(name => {
    if (name === "./host/mobile") return { ...mobile, interfaces: () => [],
      control: input => input.op === "start" ? { op: "start", host: "192.168.1.1" } : mobile.control(input) };
    if (name === "./host/profile") return { profileKey: () => "0".repeat(64) };
    return name.startsWith("./host/") ? require("." + name) : require(name);
  }, mod, __dirname);
  const profile = fs.mkdtempSync(path.join(__dirname, "isolated-revoke-"));
  t.after(() => fs.rmSync(profile, { recursive: true, force: true }));
  const file = path.join(profile, "fixture.jsonl");
  fs.writeFileSync(file, "");
  const session = { id: "internal", rawSessionId: "codex:01234567-abcd-4321-9876-abcdefabcdef",
    agentId: "codex", agentPid: 11, cwd: profile, assistantLastOutput: "private" };
  const readSessions = () => ({ sessions: [session] });
  const sessionId = mobile.summaries(readSessions())[0].id;
  const devices = ["a", "b"].map(c => ({ id: c.repeat(32), allowed: true, online: true, chats: {} }));
  const state = { status: "running", lan: { running: true, devices } };
  const handlers = new Map();
  const sender = { mainFrame: { url: pathToFileURL(path.join(__dirname, "../settings.html")).href },
    isDestroyed: () => false, send() {} };
  let host;
  const f = {
    devices, session, commands: [], inputs: 0, lan: state.lan,
    publish() { host.onChange(state); },
    control(command) {
      return handlers.get("companion-plugins:android")({ sender, senderFrame: sender.mainFrame }, command);
    },
    grant(n) { return f.control({ op: "chat", id: devices[n].id, sessionId, mode: "write" }); },
    review(n) { return f.control({ op: "reviewReply", id: devices[n].id, sessionId }); },
    request(n, op = "history") {
      return host.onRequest({ deviceId: devices[n].id, sessionId, op, operationId: "1".repeat(32), text: "test" });
    },
    notice(n) { return host.onRequest({ deviceId: devices[n].id, op: "noticeState" }); },
  };
  const close = mod.exports.attach({
    ipcMain: { handle: (k, v) => handlers.set(k, v), removeHandler: k => handlers.delete(k) },
    getSettingsWindow: () => ({ isDestroyed: () => false, webContents: sender }),
    profile, readSessions, readRuntime: () => session, pending: () => [],
    confirmReply: () => f.reviewGate?.promise ?? true,
    chatOptions: {
      confirm: () => f.confirmGate?.promise ?? true,
      history: { resolve: () => file, page: () => f.pageGate?.promise ?? { messages: [] } },
      delivery: { bind: () => ({}), async send(target, peers, proof, text, validate) {
        f.started.resolve();
        await f.gate.promise;
        if (!await validate()) return "failed";
        f.inputs++;
        return "queued";
      } },
    },
  }, options => {
    host = options;
    return { snapshot: () => state, stop() {}, android(command) {
      f.commands.push(command);
      f.beforeDispatch?.(command);
      if (command.op === "chat") {
        devices.find(d => d.id === command.id).chats[sessionId] = command.mode;
        f.publish();
      }
      return state;
    } };
  });
  t.after(close);
  f.publish();
  return f;
}

const denied = { ok: false, error: "denied" };

test("background notice reads respect the host freeze before plugin IPC and reveal no descriptions", t => {
  const f = fixture(t);
  f.session.badge = "running";
  for (const d of f.devices) d.activity = true;
  f.publish();
  const expected = f.notice(0);
  assert.deepEqual(expected, { ok: true, items: mobile.summaries({ sessions: [f.session] }, true)
    .map(row => ({ id: row.id, activity: "running" })) });
  assert.equal(expected.items.length, 1);
  f.beforeDispatch = command => {
    if (command.op === "activity") {
      assert.deepEqual(f.notice(0), denied);
      assert.deepEqual(f.notice(1), expected);
      throw Error("IPC failed");
    }
  };
  assert.throws(() => f.control({ op: "activity", id: f.devices[0].id, allowed: false }), /IPC failed/);
  f.publish();
  assert.deepEqual(f.notice(0), denied);
  assert.deepEqual(f.notice(1), expected);
});

for (const op of ["grant", "revoke", "stop"]) {
  test(op + " freezes before IPC, even on failure, stale snapshots and delayed input", async t => {
    const f = fixture(t);
    const id = f.devices[0].id;
    await f.grant(0);
    await f.grant(1);
    f.started = Promise.withResolvers();
    f.gate = Promise.withResolvers();
    f.pageGate = Promise.withResolvers();
    const page = f.request(0);
    const send = f.request(0, "send");
    await f.started.promise;
    let during;
    f.beforeDispatch = command => {
      if (command.op === op) {
        during = f.request(0, "result");
        throw Error("IPC failed");
      }
    };
    assert.throws(() => f.control({ op, id, allowed: false }), /IPC failed/);
    assert.deepEqual(await during, denied);
    for (let i = 0; i < 3; i++) f.publish();
    f.pageGate.resolve({ messages: ["private"] });
    f.gate.resolve();
    assert.deepEqual(await page, denied);
    assert.notEqual((await send).status, "queued");
    assert.equal(f.inputs, 0);
    for (const action of ["history", "send", "result"]) assert.deepEqual(await f.request(0, action), denied);
    assert.throws(() => f.grant(0), /Unavailable/);
    assert.equal((await f.request(1)).ok, op !== "stop");
  });
}

test("restoring summary needs fresh chat consent and cannot revive old confirmations", async t => {
  const f = fixture(t);
  const id = f.devices[0].id;
  await f.grant(0);
  f.confirmGate = Promise.withResolvers();
  f.reviewGate = Promise.withResolvers();
  const grant = f.grant(0);
  const review = f.review(0);
  f.control({ op: "grant", id, allowed: false });
  f.publish();
  f.devices[0].allowed = false;
  f.devices[0].chats = {};
  f.publish();
  f.control({ op: "grant", id, allowed: true });
  f.devices[0].allowed = true;
  f.publish();
  f.confirmGate.resolve(true);
  f.reviewGate.resolve(true);
  await assert.rejects(review, /changed/);
  assert.equal((await grant).chatError, true);
  assert.equal(f.commands.some(c => c.op === "shareReply"), false);
  assert.deepEqual(await f.request(0), denied);
  await f.grant(0);
  assert.equal((await f.request(0)).ok, true);
});

test("another phone stays authorized throughout pending chat and reply confirmations", async t => {
  const f = fixture(t);
  f.confirmGate = Promise.withResolvers();
  f.reviewGate = Promise.withResolvers();
  const grant = f.grant(1);
  const review = f.review(1);
  f.control({ op: "revoke", id: f.devices[0].id });
  f.devices[0].allowed = false;
  f.publish();
  f.confirmGate.resolve(true);
  f.reviewGate.resolve(true);
  await Promise.all([grant, review]);
  assert.equal((await f.request(1)).ok, true);
  assert.equal(f.commands.find(c => c.op === "shareReply").id, f.devices[1].id);
});

test("a fresh write grant cannot revive a send paused under the previous grant", async t => {
  const f = fixture(t);
  const id = f.devices[0].id;
  await f.grant(0);
  f.started = Promise.withResolvers();
  f.gate = Promise.withResolvers();
  const old = f.request(0, "send");
  await f.started.promise;
  f.control({ op: "grant", id, allowed: false });
  f.control({ op: "grant", id, allowed: true });
  f.publish(); // Stale write mode still present.
  assert.throws(() => f.grant(0), /Unavailable/);
  f.devices[0].chats = {};
  f.publish();
  await f.grant(0);
  assert.equal((await f.request(0)).ok, true);
  f.gate.resolve();
  assert.equal((await old).status, "failed");
  assert.equal(f.inputs, 0);
  assert.equal((await f.request(0, "send")).status, "failed");
  assert.equal(f.inputs, 0);
});

test("failed chat dispatch cannot leave a grant usable against an old plugin mode", async t => {
  const f = fixture(t);
  await f.grant(0);
  f.beforeDispatch = command => { if (command.op === "chat") throw Error("IPC failed"); };
  assert.equal((await f.grant(0)).chatError, true);
  f.publish();
  assert.deepEqual(await f.request(0), denied);
});

test("stop and immediate restart reject pre-stop consent even on the same phone", async t => {
  const f = fixture(t);
  await f.grant(0);
  f.confirmGate = Promise.withResolvers();
  f.reviewGate = Promise.withResolvers();
  const grant = f.grant(0);
  const review = f.review(0);
  f.control({ op: "stop" });
  f.control({ op: "start" });
  f.lan.running = false;
  f.publish();
  f.lan.running = true;
  f.devices[0].chats = {};
  f.publish();
  f.confirmGate.resolve(true);
  f.reviewGate.resolve(true);
  await assert.rejects(review, /changed/);
  assert.equal((await grant).chatError, true);
  assert.deepEqual(await f.request(0), denied);
  assert.equal(f.commands.some(c => c.op === "shareReply"), false);
  await f.grant(0);
  assert.equal((await f.request(0)).ok, true);
});

test("revoking A leaves B's final input check intact", async t => {
  const f = fixture(t);
  await f.grant(1);
  f.started = Promise.withResolvers();
  f.gate = Promise.withResolvers();
  const sending = f.request(1, "send");
  await f.started.promise;
  f.control({ op: "grant", id: f.devices[0].id, allowed: false });
  f.devices[0].allowed = false;
  f.publish();
  f.gate.resolve();
  assert.equal((await sending).status, "queued");
  assert.equal(f.inputs, 1);
});

test("unsaved revocations retain a visible warning and a payload-free retry action", () => {
  const source = fs.readFileSync(path.join(__dirname, "../host/lan-panel.js"), "utf8");
  const scope = {};
  compileFunction(source, ["globalThis"])(scope);
  let warning, retry, sent;
  const helpers = {
    buildSettingRow({ description }) {
      return { descriptionElement: { setAttribute() { warning = description; } },
        controlElement: { appendChild() {} } };
    },
    buildButton({ onClick }) { return { setAttribute(k, v) { if (v === "lan-retry-save") retry = onClick; } }; },
    buildSection() {},
  };
  scope.renderCompanionLan({ appendChild() {} }, { state: { snapshot: { lang: "zh" } }, helpers },
    { lan: { running: false, devices: [], unsavedRevocation: true } }, cmd => { sent = cmd; });
  assert.match(warning, /重启插件后旧权限可能恢复/);
  retry();
  assert.deepEqual(mobile.control({ ...sent, devices: ["invalid"] }), { op: "retrySave" });
});
