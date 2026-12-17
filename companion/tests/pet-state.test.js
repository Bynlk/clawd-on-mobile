"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { compileFunction } = require("node:vm");
const { pathToFileURL } = require("node:url");
const { petState, control } = require("../host/mobile");

const session = (state, other = {}) => ({ id: "thread", agentId: "codex", state, ...other });
const read = (...sessions) => petState({ sessions });

test("bb0f7767 logical priority precedes art hints; executing reuses working art", () => {
  const order = ["error", "notification", "sweeping", "attention", "juggling", "executing", "working", "thinking", "idle"];
  for (let i = 0; i < order.length; i++) {
    const rows = order.slice(i).map(state => session(state, { id: state }));
    const expected = order[i] === "executing" ? "working" : order[i];
    assert.equal(read(...rows), expected);
    assert.equal(read(...rows.reverse()), expected);
  }
  assert.equal(read(session("carrying"), session("juggling")), "carrying");
  assert.equal(read(session("juggling"), session("carrying")), "juggling");
  assert.equal(read(session("working", { displayHint: "clawd-working-juggling.svg" }),
    session("executing", { id: "other" })), "working");
  assert.equal(read(session("working", { displayHint: "clawd-working-thinking.svg", updatedAt: 9 }),
    session("working", { id: "other", updatedAt: 10 })), "working");
});

test("runtime visual hints apply only to the selected session and permitted working states", () => {
  const snapshot = { sessions: [session("working")] };
  for (const [displayHint, expected] of [
    ["clawd-working-thinking.svg", "thinking"], ["clawd-headphones-groove.svg", "juggling"],
    ["clawd-working-conducting.svg", "juggling"], ["clawd-working-juggling.svg", "juggling"],
    ["clawd-working-typing.svg", "working"], ["clawd-working-building.svg", "working"],
    ["unknown/private.svg", "working"],
  ]) {
    assert.equal(petState(snapshot, [], id => {
      assert.equal(id, "thread");
      return { displayHint };
    }), expected);
  }
  for (const wrong of [{ state: "idle" }, { profileId: "ssh" }, { rawSessionId: "other" }, { agentId: "other" }]) {
    assert.equal(petState(snapshot, [], () => ({ ...wrong, displayHint: "clawd-working-thinking.svg" })), "working");
  }
  assert.equal(read(session("idle", { displayHint: "clawd-working-juggling.svg" })), "idle");
  assert.equal(read(session("idle", { effectiveState: "juggling", activeSubagentCount: 1 })), "juggling");
});

test("only current permitted sessions contribute; live waiting maps to notification, never a guessed state", () => {
  for (const hidden of [{ hiddenFromHud: true }, { hudHiddenByPreference: true }, { headless: true }, { state: "sleeping" }]) {
    assert.equal(read(session("error", { pendingAttention: true, ...hidden })), "idle");
  }
  assert.equal(read(), "idle");
  assert.equal(petState(null), "idle");
  assert.equal(read(session("private"), session("constructor")), "idle");
  assert.equal(read(session("idle", { badge: "done", lastEvent: { rawEvent: "Notification" } })), "idle");
  assert.equal(read(session("idle", { pendingAttention: true })), "notification");
  const snapshot = { sessions: [session("working")] };
  const wait = { sessionId: "thread", agentId: "codex" };
  assert.equal(petState(snapshot, [wait]), "notification");
  for (const stale of [{ _delayedResolve: true }, { res: { closed: true } }, { agentId: "other" }]) {
    assert.equal(petState(snapshot, [{ ...wait, ...stale }]), "working");
  }
  assert.throws(() => control({ op: "pet", state: "working" }));
});

test("idle session one-shots require real, recent upstream event state", () => {
  for (const [state, duration] of Object.entries({
    attention: 4000, notification: 5000, error: 5000, sweeping: 5500, carrying: 3000,
  })) {
    const project = age => petState({ sessions: [session("idle")] }, [],
      () => ({ recentEvents: [{ state, at: 10000 }] }), 10000 + age);
    assert.equal(project(-1), "idle");
    assert.equal(project(duration - 1), state);
    assert.equal(project(duration), "idle");
  }
  assert.equal(petState({ sessions: [session("idle")] }, [],
    () => ({ recentEvents: [{ state: "error", at: 1 }, { state: "idle", at: 2 }] }), 3), "idle");
});

test("host rechecks offline device activity consent without chat and never caches old data", t => {
  // Reproduce the packaged host's module paths without starting Electron.
  const mod = { exports: {} };
  compileFunction(fs.readFileSync(path.join(__dirname, "../host/main.js"), "utf8"),
    ["require", "module", "__dirname"])(name => {
    if (name === "./host/mobile") return { ...require("../host/mobile"), interfaces: () => [] };
    return name.startsWith("./host/") ? require("." + name) : require(name);
  }, mod, __dirname);
  const handlers = new Map();
  const sender = { mainFrame: { url: pathToFileURL(path.join(__dirname, "../settings.html")).href },
    isDestroyed: () => false, send() {} };
  const id = "a".repeat(32);
  const device = { id, allowed: true, activity: true, online: false };
  const state = { status: "running", lan: { devices: [device], running: true } };
  let current = session("working", { cwd: "private", assistantLastOutput: "secret" });
  let host;
  const close = mod.exports.attach({
    ipcMain: { handle: (k, fn) => handlers.set(k, fn), removeHandler: k => handlers.delete(k) },
    getSettingsWindow: () => ({ isDestroyed: () => false, webContents: sender }),
    readSessions() {
      if (current === null) throw Error("no snapshot");
      return { sessions: [current] };
    },
  }, options => {
    host = options;
    return { snapshot: () => state, stop() {}, android: () => state };
  });
  t.after(close);
  const poll = () => host.onRequest({ op: "pet", deviceId: id });
  const denied = { ok: false, error: "denied" };
  assert.deepEqual(poll(), { ok: true, state: "working" });
  current = null;
  assert.deepEqual(poll(), { ok: true, state: "idle" });
  current = session("thinking");
  assert.deepEqual(poll(), { ok: true, state: "thinking" });
  assert.deepEqual(host.onRequest({ op: "pet", deviceId: "b".repeat(32) }), denied);
  device.activity = false;
  assert.deepEqual(poll(), denied);
  device.activity = true;
  const action = command => handlers.get("companion-plugins:android")({ sender, senderFrame: sender.mainFrame }, command);
  action({ op: "activity", id, allowed: false });
  host.onChange(state); // stale snapshot
  assert.deepEqual(poll(), denied);
  action({ op: "activity", id, allowed: true });
  assert.equal(poll().state, "thinking");
  action({ op: "grant", id, allowed: false });
  assert.deepEqual(poll(), denied);
});
