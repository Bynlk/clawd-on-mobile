"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { EventEmitter, once } = require("node:events");
const { fork } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { createRuntime } = require("../host/runtime");
const { PING, PONG, READY } = require("../sdk/lifecycle");

function fixture(t, options = {}) {
  const children = [];
  const states = [];
  const runtime = createRuntime({
    onChange: state => states.push(state),
    fork(file, args, settings) {
      const child = Object.assign(new EventEmitter(), {
        file, args, settings, killed: 0, sent: [],
        kill() { this.killed++; return true; },
        postMessage(value) { this.sent.push(value); },
      });
      children.push(child);
      return child;
    },
    ...options,
  });
  t.after(() => runtime.stop());
  return { runtime, children, states };
}

test("disabled by default, only launches the fixed entry and publishes immutable state", t => {
  const { runtime, children, states } = fixture(t);
  assert.deepEqual(runtime.snapshot(), { enabled: false, status: "disabled", error: null, version: "0.1.0" });
  for (const value of [1, null, {}, "true"]) assert.throws(() => runtime.setEnabled(value), TypeError);
  runtime.setEnabled(false);
  assert.equal(children.length, 0);
  runtime.setEnabled(true);
  runtime.setEnabled(true);
  const [child] = children;
  assert.equal(children.length, 1);
  assert.equal(child.file, path.resolve(__dirname, "../plugins/android/index.js"));
  assert.deepEqual(child.args, []);
  assert.deepEqual(child.settings.execArgv, []);
  assert.ok(Object.keys(child.settings.env).every(key => key === "SystemRoot"));
  child.emit("message", READY);
  runtime.setEnabled(true);
  assert.equal(runtime.snapshot().status, "running");
  assert.ok(Object.isFrozen(runtime.snapshot()));
  runtime.stop();
  runtime.stop();
  child.emit("exit", 0);
  runtime.setEnabled(true);
  assert.equal(children.length, 1);
  assert.equal(child.killed, 1);
  assert.deepEqual(states.map(s => s.status), ["starting", "running", "disabled"]);
});

test("disable before spawn and rapid restart ignore stale events", t => {
  const { runtime, children } = fixture(t);
  runtime.setEnabled(true);
  runtime.setEnabled(false);
  runtime.setEnabled(true);
  const [old, active] = children;
  old.emit("spawn");
  assert.equal(old.killed, 2);
  old.emit("message", READY);
  old.emit("error", new Error("private information"));
  old.emit("exit", 1);
  assert.equal(runtime.snapshot().status, "starting");
  active.emit("message", READY);
  assert.equal(runtime.snapshot().status, "running");
  assert.equal(active.killed, 0);
});

test("bad handshake, crash and fork exceptions fail closed and allow manual recovery", t => {
  const { runtime, children } = fixture(t);
  runtime.setEnabled(true);
  children[0].emit("message", { type: READY, secret: "private information" });
  assert.equal(runtime.snapshot().error, "PROTOCOL_ERROR");
  assert.equal(children[0].killed, 1);
  runtime.setEnabled(true);
  children[1].emit("message", READY);
  children[1].emit("error", new Error("private information"));
  assert.deepEqual(runtime.snapshot(), { status: "error", error: "PROCESS_EXIT", enabled: false, version: "0.1.0" });
  runtime.setEnabled(true);
  children[2].emit("exit", 0);
  assert.equal(runtime.snapshot().error, "PROCESS_EXIT");
  assert.equal(children.length, 3);
  assert.equal(runtime.setEnabled(false).status, "disabled");
  const broken = fixture(t, { fork() { throw new Error("private information"); } });
  assert.equal(broken.runtime.setEnabled(true).error, "START_FAILED");
});

test("reentrant disable cancels startup and observer failures do not own lifetime", t => {
  const { runtime, children } = fixture(t, {
    onChange(state) {
      if (state.status === "starting") runtime.setEnabled(false);
      else throw new Error("settings window closed");
    },
  });
  assert.equal(runtime.setEnabled(true).status, "disabled");
  assert.equal(children.length, 0);
});

test("reject incompatible or corrupted bundled inputs before fork", t => {
  const { runtime, children } = fixture(t);
  const read = fs.readFileSync;
  let patch;
  t.mock.method(fs, "readFileSync", (file, ...args) => {
    const data = read(file, ...args);
    if (path.basename(file) !== "manifest.json") return data;
    return JSON.stringify({ ...JSON.parse(data), ...patch });
  });
  for (patch of [{ entry: "../other.js" }, { api: 2 }, { integrity: "" },
    { permissions: ["network.lan", "storage.devices", "sessions.summary"] }, { permissions: ["sessions"] }, { platforms: [] }, { source: "third-party" }]) {
    assert.equal(runtime.setEnabled(true).error, "INVALID_PLUGIN");
    runtime.setEnabled(false);
  }
  assert.equal(children.length, 0);
});

test("startup and heartbeat deadlines terminate unresponsive children", t => {
  t.mock.timers.enable({ apis: ["setTimeout"] });
  const { runtime, children } = fixture(t, { startMs: 100, heartbeatMs: 200 });
  runtime.setEnabled(true);
  t.mock.timers.tick(100);
  assert.equal(runtime.snapshot().error, "START_TIMEOUT");
  assert.equal(children[0].killed, 1);
  runtime.setEnabled(true);
  const child = children[1];
  child.emit("message", READY);
  t.mock.timers.tick(200);
  assert.deepEqual(child.sent, [PING]);
  child.emit("message", PONG);
  t.mock.timers.tick(200);
  assert.equal(runtime.snapshot().status, "running");
  t.mock.timers.tick(200);
  assert.equal(runtime.snapshot().error, "HEARTBEAT_TIMEOUT");
  assert.equal(child.killed, 1);
});

test("SDK uses Electron parentPort envelopes and rejects unknown commands", () => {
  const sent = [];
  const port = Object.assign(new EventEmitter(), { postMessage: message => sent.push(message) });
  const module = {};
  let refreshes = 0;
  let expire;
  vm.runInNewContext(fs.readFileSync(require.resolve("../sdk/lifecycle"), "utf8"), {
    module,
    process: {
      parentPort: port,
      exit(code) { throw new Error("exit " + code); },
    },
    setTimeout(callback, timeout) {
      assert.equal(timeout, 60_000);
      expire = callback;
      return { refresh() { refreshes++; } };
    },
  });
  module.exports.serve();
  assert.deepEqual(sent, [READY]);
  port.emit("message", { data: PING });
  assert.deepEqual(sent, [READY, PONG]);
  assert.equal(refreshes, 1);
  assert.throws(() => port.emit("message", { data: "unknown" }), /exit 1/);
  assert.throws(expire, /exit 1/);
});

test("real Node child responds to heartbeat, reports crash and exits after recovery", { timeout: 12_000 }, async t => {
  let child;
  const { runtime } = fixture(t, {
    heartbeatMs: 250,
    fork(...args) {
      child = fork(...args);
      return child;
    },
  });
  runtime.setEnabled(true);
  assert.notEqual(child.pid, process.pid);
  assert.equal((await once(child, "message"))[0], READY);
  assert.equal(runtime.snapshot().status, "running");
  assert.equal((await once(child, "message"))[0], PONG);
  const crashed = once(child, "exit");
  child.kill();
  await crashed;
  assert.equal(runtime.snapshot().error, "PROCESS_EXIT");
  runtime.setEnabled(true);
  await once(child, "message");
  const exited = once(child, "exit");
  runtime.setEnabled(false);
  await exited;
  assert.equal(runtime.snapshot().status, "disabled");
});

function runningLan(t, options) {
  const f = fixture(t, options);
  f.runtime.setEnabled(true);
  const [child] = f.children;
  child.pid = 123;
  child.emit("message", READY);
  f.runtime.android({ op: "start" });
  const stale = { type: "android:state", value: { running: true, devices: ["a", "b"].map(id =>
    ({ id, allowed: true, activity: true, chats: { s: "write" }, replySessionId: "s" })) } };
  child.emit("message", stale);
  return { ...f, child, stale };
}

test("queued requests cannot run after disable, exit or a LAN stop/start boundary", async t => {
  for (const action of ["disable", "exit", "stop", "restart"]) {
    const seen = [];
    const { runtime, child } = runningLan(t, { onRequest: value => seen.push(value) });
    const ask = request => child.emit("message", { type: "android:request", requestId: "a".repeat(32), request });
    ask("before");
    if (action === "disable") runtime.setEnabled(false);
    else if (action === "exit") child.emit("exit");
    else {
      runtime.android({ op: "stop" });
      ask("stopped");
      if (action === "restart") {
        runtime.android({ op: "start" });
        ask("fresh");
      }
    }
    await new Promise(setImmediate);
    assert.deepEqual(seen, action === "restart" ? ["fresh"] : [], action);
    assert.equal(child.sent.filter(m => m.op === "response").length, seen.length);
  }
});

test("an in-flight host result never crosses into a restarted LAN on the same child", async t => {
  const pending = Promise.withResolvers();
  let calls = 0;
  const { runtime, child } = runningLan(t, { onRequest: () => ++calls === 1 ? pending.promise : "fresh" });
  const ask = () => child.emit("message", { type: "android:request", requestId: "b".repeat(32), request: {} });
  ask();
  await new Promise(setImmediate);
  assert.equal(calls, 1);
  runtime.android({ op: "stop" });
  runtime.android({ op: "start" });
  pending.resolve("old");
  ask();
  await new Promise(setImmediate);
  assert.deepEqual(child.sent.filter(m => m.op === "response").map(m => m.response), ["fresh"]);
});

for (const command of [
  { op: "stop" }, { op: "revoke" }, { op: "clearReply" }, { op: "grant", allowed: false },
  { op: "activity", allowed: false }, { op: "chat", mode: null }, { op: "chat", mode: "read" },
  { op: "relayHistory", allowed: false },
]) {
  test("withdrawal IPC failure retires the Electron handle: " + JSON.stringify(command), t => {
    const { runtime, child, states, stale } = runningLan(t);
    child.postMessage = () => { throw Error("private data"); };
    const state = runtime.android({ ...command, id: "a", sessionId: "s" });
    assert.equal(child.killed, 1);
    assert.deepEqual(state, { enabled: false, status: "error", error: "REVOCATION_IPC_FAILED", version: "0.1.0" });
    assert.equal(states.at(-1), state);
    child.emit("message", stale);
    assert.equal(runtime.snapshot(), state);
    assert.throws(() => runtime.android({ op: "sessions", rows: [] }), /not running/);
  });
}

test("withdrawal Node callback failure retires only its original process", async t => {
  const { runtime, child, children } = runningLan(t);
  delete child.postMessage;
  const callbacks = [];
  child.send = (value, cb) => { callbacks.push(cb); return false; };
  for (const id of ["a", "b"]) runtime.android({ op: "revoke", id });
  assert.equal(child.killed, 0);
  await new Promise(resolve => setImmediate(resolve));
  callbacks[0](Error("broken IPC"));
  assert.equal(child.killed, 1);
  assert.equal(runtime.snapshot().error, "REVOCATION_IPC_FAILED");
  runtime.setEnabled(true);
  children[1].emit("message", READY);
  callbacks[1](Error("late failure"));
  assert.equal(children[1].killed, 0);
  assert.equal(runtime.snapshot().status, "running");
});

test("withdrawal on disconnected or throwing Node IPC fails closed", t => {
  for (const connected of [false, true]) {
    const { runtime, child } = runningLan(t);
    delete child.postMessage;
    child.connected = connected;
    child.send = t.mock.fn(() => { throw Error("write failed"); });
    runtime.android({ op: "grant", id: "a", allowed: false });
    assert.equal(child.send.mock.callCount(), Number(connected));
    assert.equal(child.killed, 1);
    assert.equal(runtime.snapshot().error, "REVOCATION_IPC_FAILED");
  }
});

test("withdrawal under Node backpressure preserves the other phone on success", t => {
  const { runtime, child, stale } = runningLan(t);
  delete child.postMessage;
  let callback;
  child.send = (value, cb) => { callback = cb; return false; };
  runtime.android({ op: "revoke", id: "a" });
  callback(null);
  child.emit("message", { type: "android:state", value: { running: true, devices: stale.value.devices.slice(1) } });
  assert.equal(child.killed, 0);
  assert.equal(runtime.snapshot().status, "running");
  assert.equal(runtime.snapshot().lan.devices[0].id, "b");
});

test("withdrawal failure terminates a real isolated Node child before its next heartbeat", { timeout: 5000 }, async t => {
  let child;
  const { runtime } = fixture(t, {
    fork(...args) { child = fork(...args); return child; },
  });
  runtime.setEnabled(true);
  await once(child, "message");
  const exited = once(child, "exit");
  // Keep the real child and its kill handle, simulate only the control channel.
  // No profile, network listener or actual pairing is needed.
  t.mock.method(child, "send", (value, callback) => {
    if (value.op === "revoke") queueMicrotask(() => callback(Error("broken IPC")));
    return true;
  });
  runtime.android({ op: "start" });
  runtime.android({ op: "revoke", id: "a" });
  await exited;
  assert.equal(runtime.snapshot().error, "REVOCATION_IPC_FAILED");
  assert.equal(child.killed, true);
});
