"use strict";

const { pathToFileURL } = require("node:url");
const path = require("node:path");
const { createRuntime } = require("./host/runtime");

const READ = "companion-plugins:snapshot";
const WRITE = "companion-plugins:set-enabled";
const CHANGE = "companion-plugins:changed";
const settingsURL = pathToFileURL(path.join(__dirname, "..", "settings.html")).href;
let dispose;

function attach({ ipcMain, getSettingsWindow }, factory = createRuntime) {
  let revision = 0;
  let closed = false;
  const installed = [];
  function target() {
    const win = getSettingsWindow();
    if (!win || win.isDestroyed()) return null;
    const wc = win.webContents;
    return wc && !wc.isDestroyed() && wc.mainFrame?.url === settingsURL ? wc : null;
  }
  function view({ enabled, status, error, version }) {
    return { enabled, status, error, version, revision };
  }
  const runtime = factory({ onChange(snapshot) {
    if (closed) return;
    revision++;
    // Closing the window between a process event and delivery is harmless.
    try { target()?.send(CHANGE, view(snapshot)); } catch { /* reload reads current state */ }
  } });
  function close() {
    if (closed) return;
    closed = true;
    for (const channel of installed) ipcMain.removeHandler(channel);
    runtime.stop();
  }
  function handle(channel, action) {
    ipcMain.handle(channel, (event, ...args) => {
      const wc = target();
      if (closed || !wc || wc !== event.sender || event.senderFrame !== wc.mainFrame) {
        throw new Error("Invalid settings sender");
      }
      return view(action(args));
    });
    installed.push(channel);
  }
  try {
    handle(READ, args => {
      if (args.length) throw new Error("Unexpected arguments");
      return runtime.snapshot();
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
    try { dispose ??= attach(context); }
    catch { console.warn("Companion plugin host unavailable"); }
  },
  stop() {
    try { dispose?.(); }
    catch { console.warn("Companion plugin host cleanup failed"); }
    dispose = undefined;
  },
};
