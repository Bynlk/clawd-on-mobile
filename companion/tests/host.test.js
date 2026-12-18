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
  const closeRelay = attach({ ipcMain, getSettingsWindow: () => ({
    webContents: sender, isDestroyed: () => false,
  }), chooseRelay() {
    prompts++;
    return next.promise;
  } }, () => ({
    snapshot: () => status,
    android(command) { sent.push(command); return status; },
    stop() {},
  }));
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
});
