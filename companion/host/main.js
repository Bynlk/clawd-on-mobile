"use strict";

const { pathToFileURL } = require("node:url");
const path = require("node:path");
const { createRuntime } = require("./host/runtime");

const { interfaces, control, summaries } = require("./host/mobile");
const { profileKey } = require("./host/profile");
const replies = require("./host/replies");
const READ = "companion-plugins:snapshot";
const WRITE = "companion-plugins:set-enabled";
const CHANGE = "companion-plugins:changed";
const settingsURL = pathToFileURL(path.join(__dirname, "..", "settings.html")).href;
let dispose;

function attach({ ipcMain, getSettingsWindow, profile, secureStorage, readSessions, confirmReply = replies.ask }, factory = createRuntime) {
  let revision = 0;
  let closed = false;
  const installed = [];
  function target() {
    const win = getSettingsWindow();
    if (!win || win.isDestroyed()) return null;
    const wc = win.webContents;
    return wc && !wc.isDestroyed() && wc.mainFrame?.url === settingsURL ? wc : null;
  }
  let reviewing = false;
  let choices = [];
  let transferEpoch = 0;
  let recipients = "";
  function view({ enabled, status, error, version, lan, failed }) {
    return { enabled, status, error, version, revision, lan, failed, choices,
      hosts: status === "running" ? interfaces() : [] };
  }
  let polling;
  let sharingActivity = false;
  function updateSessions() {
    let rows = [];
    choices = [];
    try {
      const allowActivity = runtime.snapshot().lan?.devices.some(d => d.allowed && d.activity);
      const snapshot = readSessions?.();
      rows = summaries(snapshot, allowActivity);
      choices = replies.choices(snapshot);
    } catch { /* clear stale summaries */ }
    try { runtime.android({ op: "sessions", rows }); } catch { /* child shutting down */ }
  }
  const runtime = factory({ profile, onChange(snapshot) {
    if (closed) return;
    const allowed = snapshot.lan?.running && snapshot.lan.devices.some(d => d.allowed);
    const ids = allowed ? snapshot.lan.devices.filter(d => d.allowed && d.online).map(d => d.id).join(",") : "";
    if (ids !== recipients) transferEpoch++;
    recipients = ids;
    if (!allowed) choices = [];
    const activity = !!allowed && snapshot.lan.devices.some(d => d.allowed && d.activity);
    if (allowed && (!polling || activity !== sharingActivity)) updateSessions();
    sharingActivity = activity;
    if (allowed && !polling) {
      polling = setInterval(updateSessions, 3000);
    } else if (!allowed && polling) {
      clearInterval(polling);
      polling = null;
      if (snapshot.lan) runtime.android({ op: "sessions", rows: [] });
    }
    revision++;
    // Closing the window between a process event and delivery is harmless.
    try { target()?.send(CHANGE, view(snapshot)); } catch { /* reload reads current state */ }
  } });
  function close() {
    if (closed) return;
    closed = true;
    clearInterval(polling);
    for (const channel of installed) ipcMain.removeHandler(channel);
    runtime.stop();
  }
  function handle(channel, action) {
    ipcMain.handle(channel, (event, ...args) => {
      const wc = target();
      if (closed || !wc || wc !== event.sender || event.senderFrame !== wc.mainFrame) {
        throw new Error("Invalid settings sender");
      }
      const result = action(args);
      return result instanceof Promise ? result.then(view) : view(result);
    });
    installed.push(channel);
  }
  try {
    handle(READ, args => {
      if (args.length) throw new Error("Unexpected arguments");
      return runtime.snapshot();
    });
    handle("companion-plugins:android", args => {
      if (args.length !== 1) throw Error("Expected one Android action");
      const command = control(args[0]);
      if (command.op === "reviewReply") {
        if (reviewing) throw Error("Confirmation pending");
        const owner = target();
        const epoch = transferEpoch;
        reviewing = true;
        return replies.review({
          select() {
            const lan = runtime.snapshot().lan;
            if (closed || epoch !== transferEpoch || target() !== owner || !lan?.running) return null;
            const device = lan.devices.find(d => d.id === command.id);
            return replies.proposal(device, readSessions?.(), command.sessionId);
          },
          confirm: item => confirmReply(getSettingsWindow(), item),
          send: action => runtime.android(action),
        }).then(() => runtime.snapshot()).finally(() => { reviewing = false; });
      }
      if (command.op === "start") {
        if (runtime.snapshot().status !== "running") throw Error("Plugin not running");
        command.profileKey = profileKey(profile, secureStorage);
      }
      return runtime.android(command);
    });
    handle(WRITE, args => {
      if (args.length !== 1 || typeof args[0] !== "boolean") throw new Error("Expected boolean");
      return runtime.setEnabled(args[0]);
    });
    return close;
  } catch (error) {
    close();
    throw error;
  }
}

module.exports = {
  attach,
  start(context) {
    try { dispose ??= attach({ ...context,
      secureStorage: require("electron").safeStorage,
      profile: context.profile || path.join(require("electron").app.getPath("userData"), "companion", "android") }); }
    catch { console.warn("Companion plugin host unavailable"); }
  },
  stop() {
    try { dispose?.(); }
    catch { console.warn("Companion plugin host cleanup failed"); }
    dispose = undefined;
  },
};
