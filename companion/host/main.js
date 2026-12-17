"use strict";

const { pathToFileURL } = require("node:url");
const path = require("node:path");
const { createRuntime } = require("./host/runtime");

const { interfaces, control, summaries } = require("./host/mobile");
const { profileKey } = require("./host/profile");
const replies = require("./host/replies");
const { createChat } = require("./host/chat");
const { createDelivery } = require("./host/delivery");
const READ = "companion-plugins:snapshot";
const WRITE = "companion-plugins:set-enabled";
const CHANGE = "companion-plugins:changed";
const settingsURL = pathToFileURL(path.join(__dirname, "..", "settings.html")).href;
let dispose;

async function confirmChat(win, { name, code, row, mode }) {
  const { dialog, app } = require("electron");
  const zh = app.getLocale().startsWith("zh");
  const send = mode === "write";
  const message = zh ? (send ? "允许读取历史、持续查看回复并发送消息？" : "允许读取历史并持续查看回复？")
    : (send ? "Allow history, live replies and sending?" : "Allow history and live replies?");
  const detail = zh ? "只授权这台手机上的这个会话。历史可能包含隐私。无需逐条确认，断开或撤销后结束。"
    : "This phone and session only. History may contain private data. No per-message confirmation until disconnect or revocation.";
  const result = await dialog.showMessageBox(win, {
    type: "warning", buttons: zh ? ["取消", "授权"] : ["Cancel", "Allow"], cancelId: 0, defaultId: 0,
    message, detail: [name + " · " + code, row.project + " · " + row.title, detail].join("\n"),
  });
  return result.response === 1;
}

function attach({ ipcMain, getSettingsWindow, profile, secureStorage, readSessions, readRuntime, pending, chatOptions, confirmReply = replies.ask }, factory = createRuntime) {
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
  let targets = [];
  let transferEpoch = 0;
  let recipients = "";
  function view({ enabled, status, error, version, lan, failed, chatError }) {
    return { enabled, status, error, version, revision, lan, failed, chatError, choices, targets,
      hosts: status === "running" ? interfaces() : [] };
  }
  let polling;
  let sharingActivity = false;
  function updateSessions() {
    let rows = [];
    choices = [];
    targets = [];
    try {
      const allowActivity = runtime.snapshot().lan?.devices.some(d => d.allowed && d.activity);
      const snapshot = readSessions?.();
      rows = summaries(snapshot, allowActivity, allowActivity ? pending?.() : undefined);
      choices = replies.choices(snapshot);
      targets = chat ? chat.listed(snapshot) : [];
    } catch { /* clear stale summaries */ }
    try { runtime.android({ op: "sessions", rows }); } catch { /* child shutting down */ }
  }
  const chat = readRuntime && pending && createChat({
    profile, readSessions, readRuntime, pending, getLan: () => runtime.snapshot().lan,
    dispatch: command => runtime.android(command),
    delivery: chatOptions?.delivery || createDelivery(),
    history: chatOptions?.history,
    confirm: chatOptions?.confirm || (item => confirmChat(getSettingsWindow(), item)),
  });
  const runtime = factory({ profile, onRequest: request => chat?.request(request) || { ok: false, error: "denied" },
    onChange(snapshot) {
    if (closed) return;
    const allowed = snapshot.lan?.running && snapshot.lan.devices.some(d => d.allowed);
    const ids = allowed ? snapshot.lan.devices.filter(d => d.allowed && d.online).map(d => d.id).join(",") : "";
    if (ids !== recipients) transferEpoch++;
    recipients = ids;
    if (!allowed) { choices = []; targets = []; }
    chat?.reconcile(snapshot.lan);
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
      if (command.op === "chat") {
        if (!chat) throw Error("Unavailable");
        const owner = target();
        const epoch = transferEpoch;
        return chat.authorize(command, () => !closed && epoch === transferEpoch && target() === owner)
          .then(() => runtime.snapshot())
          .catch(() => ({ ...runtime.snapshot(), chatError: true }));
      }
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
