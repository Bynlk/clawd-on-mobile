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

async function verifyHandoff({ click, read, paired, phone, pin }) {
  const dir = path.join(profile, "handoff");
  const { relay, fingerprint } = await require("../relay/private-start").startPrivate(phoneHost, 48494, pin, dir);
  const oldOpen = dialog.showOpenDialog, oldReview = dialog.showMessageBox;
  try {
    const { connectRelay } = require("../relay/client");
    const config = require("../relay/desktop-config").readDesktopRelay(path.join(dir, "desktop.json"));
    const bad = (fingerprint.startsWith("0") ? "1" : "0") + fingerprint.slice(1);
    await assert.rejects(connectRelay({ ...config, role: "offer", fingerprint: bad }), /certificate changed/);
    await assert.rejects(connectRelay({ ...config, role: "offer", ca: require("../relay/private-start").certificate(phoneHost).cert }),
      error => /CERT|SIGNATURE|ISSUER/.test(error.code));
    const { createRelay } = require("../relay/server");
    const other = require("../relay/private-start").certificate(phoneHost);
    const local = createRelay(other);
    try {
      const port = await local.listen();
      const wrongHost = { ...config, port, hostname: "127.0.0.1", ca: other.cert, role: "offer",
        fingerprint: new (require("node:crypto").X509Certificate)(other.cert).fingerprint256.replaceAll(":", "").toLowerCase() };
      await assert.rejects(connectRelay(wrongHost), { code: "ERR_TLS_CERT_ALTNAME_INVALID" });
    } finally { await local.close(); }
    const files = ["desktop.json", "android.json", "android.json"];
    const result = [1, 0, 1, 1];
    dialog.showOpenDialog = async (_win, options) => {
      assert.deepEqual(options.properties, ["openFile"]);
      return { canceled: false, filePaths: [path.join(dir, files.shift())] };
    };
    dialog.showMessageBox = async (_win, options) => {
      assert.equal(options.defaultId, 0);
      if (result.length <= 2) {
        assert.ok(options.detail.includes(phone.code) && options.detail.includes(fingerprint));
      }
      return { response: result.shift(), checkboxChecked: false };
    };
    const setup = "[data-settings-focus-key=lan-relay-profile-" + phone.id + "]";
    await click("[data-settings-focus-key=lan-relay]");
    await waitFor("relay start", async () => (await read()).lan.relayActive);
    await click(setup);
    await waitFor("pending profile", async () => (await paired()).profilePending);
    await click(setup);
    await waitFor("profile cancelled", async () => !(await paired()).profilePending);
    await click(setup);
    await waitFor("second offer", async () => (await paired()).profilePending);
    assert.equal(files.length + result.length, 0);
    const visible = JSON.stringify(await read());
    const phoneConfig = JSON.parse(fs.readFileSync(path.join(dir, "android.json")));
    assert.ok(!visible.includes(phoneConfig.dialSecret) && !visible.includes(phoneConfig.route) && !visible.includes("profileLease"));
    fs.writeFileSync(path.join(profile, "ready"), fingerprint, { flag: "wx" });
    await waitFor("one-time pickup", async () => !(await paired()).profilePending);
    await waitFor("relay confirmed", () => fs.existsSync(path.join(profile, "received")));
    await click("[data-settings-focus-key=lan-relay]");
    await waitFor("relay stopped", async () => !(await read()).lan.relayActive);
    console.log("Verified relay setup on the full desktop and emulator");
  } finally {
    dialog.showOpenDialog = oldOpen;
    dialog.showMessageBox = oldReview;
    await relay.close();
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

async function smoke() {
  await app.whenReady();
  const settings = await waitFor("complete settings window", () => BrowserWindow.getAllWindows()
    .map(win => win.webContents).find(wc => wc.getURL() === settingsURL && !wc.isLoadingMainFrame()));
  settings.on("render-process-gone", (_event, details) => {
    console.error("Isolated settings renderer exited:", details.reason, details.exitCode);
  });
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
  const oldOpen = dialog.showOpenDialog;
  const oldMessage = dialog.showMessageBox;
  const localManifest = path.join(profile, "manifest-preview.json");
  const literal = "<b>local sample</b>";
  fs.writeFileSync(localManifest, JSON.stringify({ api: 1, id: "local-example", version: "1.0.0",
    name: "Local example", description: "Read-only fixture", permissions: [],
    settings: [{ label: "Literal", text: literal }] }));
  let previewed = false;
  try {
    dialog.showOpenDialog = async () => ({ canceled: true, filePaths: [] });
    dialog.showMessageBox = async () => { throw Error("Cancelled preview displayed a dialog"); };
    await run("window.companionPlugins.previewManifest()");
    dialog.showOpenDialog = async () => ({ canceled: false, filePaths: [localManifest] });
    dialog.showMessageBox = async (_window, options) => {
      assert.ok(options.detail.includes(literal));
      previewed = true;
      return { response: 0 };
    };
    await click("[data-settings-focus-key=companion-preview-manifest]");
    await waitFor("local manifest preview", () => previewed);
    assert.equal((await read()).status, "disabled");
  } finally {
    dialog.showOpenDialog = oldOpen;
    dialog.showMessageBox = oldMessage;
    fs.rmSync(localManifest, { force: true });
  }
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
    const manual = "document.querySelector('#content details[data-manual-invitation]')";
    assert.equal(await run(`Boolean(${manual}?.querySelector('pre'))`), false);
    await run(`${manual}.open = true`);
    await waitFor("manual invitation disclosure", async () => {
      const text = await run(`${manual}?.querySelector('pre')?.textContent ?? null`);
      return text !== null && text === (await read()).lan.invite?.text && JSON.parse(text).pin === state.lan.pin;
    });
    await run(`${manual}.open = false`);
    await waitFor("manual invitation cleared", () => run(`!${manual}?.querySelector('pre')`));
  }
  const claudeMode = app.commandLine.getSwitchValue("clawd-check-claude");
  if (phoneHost && claudeMode) {
    await require("./desktop-claude-check")({ click, read, profile, root, state, waitFor, mode: claudeMode,
      external: app.commandLine.hasSwitch("clawd-external-phone"), context: desktopContext });
  } else if (phoneHost) {
    const paired = async () => (await read()).lan.devices[0];
    const confirmation = path.join(profile, "confirm");
    if (!pass) {
      const qr = (await read()).lan.invite.qr;
      fs.writeFileSync(path.join(profile, "pair.gif"), Buffer.from(qr.split(",")[1], "base64"), { flag: "wx" });
      await waitFor("emulator confirmation", () => fs.existsSync(confirmation));
      const phone = await paired();
      assert.equal(phone.code, fs.readFileSync(confirmation, "utf8").trim());
      assert.equal(phone.allowed, false);
      if (app.commandLine.hasSwitch("clawd-check-handoff")) {
        await verifyHandoff({ click, read, paired, phone, pin: state.lan.pin });
      }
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
  } else {
    const { connectTestPhone } = require("./desktop-claude-check");
    const invitation = JSON.parse((await read()).lan.invite.text);
    assert.equal(invitation.pin, state.lan.pin);
    const request = connectTestPhone(invitation);
    assert.equal((await request("pair")).ok, true);
    const paired = await waitFor("fixture device appeared", async () => (await read()).lan.devices[0]);
    await click('[data-settings-focus-key="lan-grant-' + paired.id + '"]');
    await waitFor("fixture summary grant", async () => (await read()).lan.devices[0]?.allowed);
    assert.equal((await request("sync")).allowed, true);
    assert.equal((await request("forget")).ok, true);
    await waitFor("fixture removed with settings responsive", async () => (await read()).lan.devices.length === 0);
    assert.equal((await request("sync")).ok, false);
    console.log("Settings remained responsive after fixture pairing removal");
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

let desktopContext;
if (app.commandLine.hasSwitch("clawd-check-claude")) {
  const inbox = require(path.join(root, "src/companion/host/approval-inbox.js"));
  const create = inbox.createApprovalInbox;
  inbox.createApprovalInbox = options => {
    const target = options.targetOf;
    const describe = options.describeApproval;
    let previous, first;
    return create({ ...options, targetOf(entry) {
      const value = target(entry);
      first ??= value;
      const trace = JSON.stringify({ identified: !!value, same: value === first, supported: !!describe?.(entry),
        entryHost: !!entry.host, subagent: !!entry.subagentId, platform: entry.platform });
      if (trace !== previous) console.log("Inbox", trace);
      previous = trace;
      return value;
    } });
  };
  const host = require(path.join(root, "src/companion/main.js"));
  const start = host.start;
  host.start = context => {
    desktopContext = context;
    return start(context);
  };
}
require(path.join(root, "src/main.js"));
smoke().catch(error => { console.error(error); app.exit(1); });
