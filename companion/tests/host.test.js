"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { EventEmitter } = require("node:events");
const { fork } = require("node:child_process");
const { pathToFileURL } = require("node:url");
const path = require("node:path");
const fs = require("node:fs");
const vm = require("node:vm");
const { build } = require("../build");

test("generated host limits IPC to the settings main frame and runs only the bundled child", async t => {
  const { root, added } = build({ host: true });
  const src = path.join(root, "src");
  const read = name => fs.readFileSync(path.join(src, name), "utf8");
  assert.ok(added.includes("src/companion/plugins/android/lan.js"));
  assert.match(read("main.js"), /__clawdHost.start\(\{ ipcMain, getSettingsWindow, readSessions: \(\) => _state\.buildSessionSnapshot\(\), readRuntime: id => sessions\.get\(id\), pending: \(\) => pendingPermissions, isPermissionEntryLive: entry => !doNotDisturb && isPermissionEntryLive\(entry\) \}\)/);
  assert.match(read("main.js"), /\.concat\(__clawdHost\?\.approvalClients\(\) \?\? \[\]\)/);
  assert.doesNotMatch(read("main.js"), /__clawdHost\.(snapshot|clients|visual)/);
  const { attach } = require(path.join(src, "companion/main"));
  const { createRuntime } = require(path.join(src, "companion/host/runtime"));
  const handlers = new Map();
  const ipcMain = {
    handle(channel, fn) { handlers.set(channel, fn); },
    removeHandler(channel) { handlers.delete(channel); },
  };
  const ipcRenderer = new EventEmitter();
  const frame = { url: pathToFileURL(path.join(src, "settings.html")).href };
  const sender = {
    mainFrame: frame, isDestroyed: () => false,
    send: (channel, data) => ipcRenderer.emit(channel, {}, data),
  };
  const event = { sender, senderFrame: frame };
  ipcRenderer.invoke = async (channel, ...args) => handlers.get(channel)(event, ...args);
  let child;
  const close = attach({ ipcMain, getSettingsWindow: () => ({
    webContents: sender, isDestroyed: () => false,
  }) }, options => createRuntime({ ...options, fork(file, args, opts) {
    child = fork(file, args, { ...opts, stdio: ["ignore", "ignore", "ignore", "ipc"] });
    return child;
  } }));
  t.after(async () => {
    close();
    if (child && child.exitCode === null && child.signalCode === null) {
      await new Promise(resolve => child.once("exit", resolve));
    }
    fs.rmSync(path.dirname(root), { recursive: true, force: true, maxRetries: 3 });
  });
  const exposed = {};
  const contextBridge = { exposeInMainWorld(key, api) { exposed[key] = api; } };
  vm.runInNewContext(read("preload-settings.js"), { process: { argv: [] }, require: () => ({ contextBridge, ipcRenderer }) });
  const api = exposed.companionPlugins;
  assert.equal((await api.snapshot()).status, "disabled");
  const write = handlers.get("companion-plugins:set-enabled");
  assert.throws(() => write({ ...event, sender: {} }, true), /sender/);
  assert.throws(() => write({ ...event, senderFrame: { ...frame } }, true), /sender/);
  assert.throws(() => write(event, true, "extra"), /boolean/);
  frame.url += ".other";
  assert.throws(() => write(event, true), /sender/);
  frame.url = frame.url.slice(0, -6);
  await assert.rejects(api.setEnabled("yes"), /boolean/);
  assert.equal(child, undefined);
  const states = [];
  let unsubscribe;
  const running = new Promise((resolve, reject) => {
    unsubscribe = api.onChange(value => {
      states.push(value.status);
      if (value.status === "running") resolve();
      if (value.status === "error") reject(new Error(value.error));
    });
  });
  assert.equal((await api.setEnabled(true)).status, "starting");
  await running;
  assert.equal((await api.snapshot()).revision, 2);
  assert.equal((await api.setEnabled(false)).status, "disabled");
  assert.deepEqual(states, ["starting", "running", "disabled"]);
  unsubscribe();
  assert.equal(ipcRenderer.listenerCount("companion-plugins:changed"), 0);
  close();
  assert.equal(handlers.size, 0);
  assert.throws(() => write(event, true), /sender/);

  const status = { enabled: true, status: "running", lan: { running: true, devices: [] } };
  const sent = [];
  const chosen = { hostname: "relay.example", port: 443, fingerprint: "f".repeat(64),
    secret: "1".repeat(64), route: "2".repeat(32) };
  let next = Promise.withResolvers();
  let prompts = 0;
  let plugin;
  const closeRelay = attach({ ipcMain, getSettingsWindow: () => ({
    webContents: sender, isDestroyed: () => false,
  }), chooseRelay() {
    prompts++;
    return next.promise;
  }, choosePhoneProfile() {
    return next.promise;
  } }, callbacks => {
    plugin = callbacks;
    return {
      snapshot: () => status,
      android(command) { sent.push(command); return status; },
      stop() {},
    };
  });
  t.after(closeRelay);
  const command = action => handlers.get("companion-plugins:android")(event, action);
  const old = command({ op: "relayStart", endpoint: { secret: "renderer-injected" } });
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(prompts, 1);
  command({ op: "relayStop" });
  next.resolve(chosen);
  await old;
  assert.deepEqual(sent, [{ op: "relayStop" }]);
  next = Promise.withResolvers();
  const fresh = command({ op: "relayStart" });
  await new Promise(resolve => setImmediate(resolve));
  next.resolve(chosen);
  const shown = JSON.stringify(await fresh);
  assert.equal(prompts, 2);
  assert.deepEqual(sent.at(-1), { op: "relayStart", endpoint: chosen });
  assert.ok(!shown.includes(chosen.secret) && !shown.includes(chosen.route));

  const direct = { id: "d".repeat(32), online: true, profileLease: "e".repeat(32) };
  Object.assign(status.lan, { relayActive: true, devices: [direct] });
  const profile = { dialSecret: "f".repeat(64) };
  const pickup = () => command({ op: "shareRelayProfile", id: direct.id, lease: "fake", profile: { fake: true } });
  for (const change of ["lease", "frame", "ok"]) {
    next = Promise.withResolvers();
    const original = sent.length;
    const attempt = pickup();
    await new Promise(resolve => setImmediate(resolve));
    assert.throws(pickup, /unavailable/);
    const frame = sender.mainFrame;
    if (change === "frame") sender.mainFrame = { ...frame };
    if (change === "lease") direct.profileLease = "a".repeat(32);
    next.resolve(profile);
    const view = JSON.stringify(await attempt);
    sender.mainFrame = frame;
    assert.ok(!view.includes(profile.dialSecret) && !view.includes(direct.profileLease));
    assert.equal(sent.length, original + Number(change === "ok"));
  }
  assert.deepEqual(sent.at(-1), { op: "shareRelayProfile", id: direct.id, lease: direct.profileLease, profile });
  command({ op: "cancelRelayProfile", id: direct.id });
  assert.deepEqual(sent.at(-1), { op: "cancelRelayProfile", id: direct.id });

  next = Promise.withResolvers();
  const scoped = command({ op: "relayStart" });
  next.resolve({ ...chosen, managedDecisions: true, backgroundNotices: true });
  await scoped;
  const { decisionRoute } = sent.at(-1);
  assert.match(decisionRoute, /^[a-f0-9]{32}$/);
  const deviceId = "a".repeat(32), decisionEpoch = "b".repeat(32);
  Object.assign(status.lan, { relayActive: true, relayNotices: true, decisionRoute,
    devices: [{ id: deviceId, allowed: true, activity: true, relayOnline: true,
      relayInteractive: true, relayLease: decisionEpoch }] });
  plugin.onChange(status);
  const notice = { op: "decisionNoticeState", deviceId, decisionRoute };
  assert.equal(plugin.onRequest(notice).ok, true);
  const view = handlers.get("companion-plugins:snapshot")(event);
  assert.equal(view.lan.devices[0].relayDecisionAlerts, true);
  assert.ok(!JSON.stringify(view).includes(decisionRoute) && !JSON.stringify(view).includes(decisionEpoch));
  const list = { op: "commandApprovals", deviceId, decisionRoute, decisionEpoch };
  assert.equal(plugin.onRequest(list).ok, true);
  assert.equal(plugin.onRequest({ ...list, decisionEpoch: "c".repeat(32) }).error, "denied");
  command({ op: "relayStop" });
  plugin.onChange(status);
  assert.equal(plugin.onRequest(notice).error, "denied");
  assert.equal(plugin.onRequest(list).error, "denied");
  assert.equal(handlers.get("companion-plugins:snapshot")(event).lan.devices[0].relayDecisionAlerts, undefined);
});
