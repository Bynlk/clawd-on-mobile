"use strict";

const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { pathToFileURL } = require("node:url");
const { setTimeout: delay } = require("node:timers/promises");
const { app, BrowserWindow, dialog, session } = require("electron");

dialog.showErrorBox = (title, message) => { console.error(title, message); app.exit(1); };
const root = app.commandLine.getSwitchValue("clawd-check-root");
const profile = app.commandLine.getSwitchValue("user-data-dir");
const phoneHost = app.commandLine.getSwitchValue("clawd-check-phone");
const work = path.resolve(__dirname, "../.work");
assert.equal(path.dirname(profile), work);
assert.ok(/^desktop-check-[a-zA-Z0-9_-]{6}$/.test(path.basename(profile)));
assert.equal(os.homedir(), profile);
assert.equal(process.env.APPDATA, profile);
assert.equal(process.env.CODEX_HOME, path.join(profile, ".codex"));
assert.equal(process.cwd(), root);
assert.equal(path.dirname(path.dirname(root)), work);
assert.equal(app.getPath("userData"), profile);
for (const name of ["sessionData", "appData", "home", "temp", "desktop", "documents", "downloads"]) {
  app.setPath(name, profile);
}
app.disableHardwareAcceleration();
app.setLoginItemSettings = app.setAsDefaultProtocolClient = () => { throw Error("System changes disabled in isolated run"); };
app.on("browser-window-created", (_, window) => {
  window.on("show", () => window.hide());
});
app.whenReady().then(() => {
  session.defaultSession.webRequest.onBeforeRequest({ urls: ["http://*/*", "https://*/*", "ws://*/*", "wss://*/*"] },
    (_details, callback) => callback({ cancel: true }));
});

const settingsURL = pathToFileURL(path.join(root, "src/settings.html")).href;
const first = path.join(profile, "verified-0");
const pass = fs.existsSync(first) ? 1 : 0;
const deadline = Date.now() + (phoneHost ? 240000 : 48000);
async function waitFor(label, predicate) {
  while (Date.now() < deadline) {
    const result = await predicate();
    if (result) return result;
    await delay(100);
  }
  throw Error("Timeout waiting for " + label);
}

async function smoke() {
  await app.whenReady();
  const settings = await waitFor("complete settings window", () => BrowserWindow.getAllWindows()
    .map(win => win.webContents).find(wc => wc.getURL() === settingsURL && !wc.isLoadingMainFrame()));
  const run = code => settings.executeJavaScript(code);
  const click = async selector => {
    const target = "document.querySelector(" + JSON.stringify(selector) + ")";
    await waitFor(selector, () => run("!!" + target + " && !" + target + ".disabled"));
    await run(target + ".click()");
  };
  const read = () => run("window.companionPlugins.snapshot()");
  assert.equal(await run("typeof require"), "undefined");
  await click("#settings-navigation-companion-plugins-tab");
  assert.equal((await read()).status, "disabled");
  const toggle = "#content [data-settings-focus-key=companion-toggle]";
  await click(toggle);
  await click("#settings-navigation-companion-android-tab");
  assert.equal((await read()).status, "running");
  await click(phoneHost ? '[data-settings-focus-key="lan-start-' + phoneHost + '"]' : "[data-settings-focus-key^=lan-start-]");
  await waitFor("LAN service", async () => (await read()).lan?.running);
  const state = await read();
  assert.ok(state.questionsAvailable && state.managedCodex?.state === "stopped");
  assert.match(state.lan.pin, /^[a-f0-9]{64}$/);
  if (!phoneHost || !pass) assert.deepEqual(state.lan.devices, []);
  if (pass) assert.equal(state.lan.pin, fs.readFileSync(first, "utf8"));
  if (!phoneHost || !pass) {
    await click("[data-settings-focus-key=lan-invite]");
    await waitFor("new pairing image", () => run("document.querySelector('#content img[src^=\"data:image/gif\"]')?.naturalWidth > 0"));
  }
  if (phoneHost) {
    const paired = async () => (await read()).lan.devices[0];
    const confirmation = path.join(profile, "confirm");
    if (!pass) {
      const qr = (await read()).lan.invite.qr;
      fs.writeFileSync(path.join(profile, "pair.gif"), Buffer.from(qr.split(",")[1], "base64"), { flag: "wx" });
      await waitFor("emulator confirmation", () => fs.existsSync(confirmation));
      const phone = await paired();
      assert.equal(phone.code, fs.readFileSync(confirmation, "utf8").trim());
      assert.equal(phone.allowed, false);
      await click("[data-settings-focus-key=lan-grant-" + phone.id + "]");
      await waitFor("summary grant", async () => (await paired()).allowed);
      const encrypted = fs.readFileSync(path.join(profile, "companion/android/lan.json"), "utf8");
      assert.ok(!encrypted.includes(phone.id) && !encrypted.includes(phone.code));
    } else {
      assert.equal(state.lan.devices.length, 1);
      const phone = await paired();
      assert.equal(phone.code, fs.readFileSync(confirmation, "utf8").trim());
      assert.equal(phone.allowed, true);
      assert.deepEqual(phone.chats, {});
      assert.equal(phone.replySessionId, null);
      assert.equal(state.lan.relayActive, false);
      await waitFor("emulator reconnection", async () => (await paired()).online);
      fs.writeFileSync(path.join(profile, "online"), "verified");
      console.log("Same paired device reconnected after full exit. Remove this computer on the phone.");
      await waitFor("emulator to remove pairing", async () => !(await paired()));
    }
  }
  await click("[data-settings-focus-key=lan-stop]");
  await waitFor("LAN stopped", async () => !(await read()).lan?.running);
  await click("#settings-navigation-companion-plugins-tab");
  await click(toggle);
  await waitFor("plugin stopped", async () => (await read()).status === "disabled");
  const windows = BrowserWindow.getAllWindows().map(win => path.basename(win.webContents.getURL()).split("?")[0]);
  assert.ok(windows.includes("index.html"), "Main pet window missing: " + windows.join(", "));
  fs.writeFileSync(path.join(profile, "verified-" + pass), state.lan.pin, { flag: "wx" });
  console.log("Full launch", pass + 1, "verified main window, settings, pairing and plugin shutdown");
  app.quit();
}

require(path.join(root, "src/main.js"));
smoke().catch(error => { console.error(error); app.exit(1); });
