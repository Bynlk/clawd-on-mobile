"use strict";

// Run with Node and a local, upstream-pinned Electron installation.
// Never load the upstream main process, hook installers or user preferences.
const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");
const { pathToFileURL } = require("node:url");

const preview = process.argv.includes("--preview");
const capture = process.argv.includes("--capture");
if (!process.versions.electron) {
  const { spawnSync } = require("node:child_process");
  const { build } = require("../build");
  const executable = require(path.resolve(process.argv[2], "node_modules/electron"));
  const { root } = build({ host: true });
  const profile = path.join(path.dirname(root), "profile");
  fs.mkdirSync(profile);
  const env = { HOME: profile, USERPROFILE: profile, APPDATA: profile, LOCALAPPDATA: profile,
    TEMP: profile, TMP: profile, TMPDIR: profile, XDG_CONFIG_HOME: profile, XDG_CACHE_HOME: profile };
  for (const key of ["SystemRoot", "WINDIR", "PATH", "DISPLAY", "XAUTHORITY"]) {
    if (process.env[key]) env[key] = process.env[key];
  }
  const result = spawnSync(executable, ["--user-data-dir=" + profile, "--disable-background-networking",
    __filename, ...process.argv.slice(3), root], { cwd: profile, env, windowsHide: true, timeout: preview ? 0 : 45000, stdio: "inherit" });
  if (result.error) throw result.error;
  assert.equal(result.status, 0);
  assert.equal(fs.readFileSync(path.join(profile, "result"), "utf8"), "passed");
  console.log(preview ? "Preview closed" : "Electron settings, sandbox bridge and utility process passed");
} else {
  const { app, BrowserWindow, ipcMain, session } = require("electron");
  const root = process.argv.at(-1);
  const src = path.join(root, "src");
  const profile = path.join(path.dirname(root), "profile");
  app.setPath("userData", profile);
  app.setPath("sessionData", profile);
  app.disableHardwareAcceleration();
  const host = require(path.join(src, "companion/main"));
  let win;
  async function smoke() {
    await app.whenReady();
    session.defaultSession.webRequest.onBeforeRequest({ urls: ["http://*/*", "https://*/*", "ws://*/*", "wss://*/*"] },
      (_details, callback) => callback({ cancel: true }));
    ipcMain.handle("settings:get-snapshot", () => ({ lang: "zh" }));
    for (const key of ["get-pet-tint-options", "get-pet-accessory-options",
      "get-pet-mouth-accessory-options", "getShortcutFailures", "list-agents", "end-text-scale-preview"]) {
      ipcMain.handle("settings:" + key, () => []);
    }
    ipcMain.handle("settings:companions", (_event, payload) => payload?.op === "list"
      ? { status: "ok", enabled: false, pets: [], assignments: {} }
      : { status: "error", message: "Read-only preview" });
    ipcMain.handle("settings:get-text-scale-context", () => ({}));
    ipcMain.handle("settings:get-startup-render-state", () => ({}));
    ipcMain.handle("doctor:run-checks", () => []);
    host.start({ ipcMain, getSettingsWindow: () => win });
    win = new BrowserWindow({
      show: false, width: 980, height: 740,
      webPreferences: { sandbox: true, contextIsolation: true, nodeIntegration: false,
        backgroundThrottling: false, preload: path.join(src, "preload-settings.js") },
    });
    win.removeMenu();
    const wc = win.webContents;
    const failures = [];
    wc.on("preload-error", (_event, _file, error) => failures.push(error.message));
    wc.setWindowOpenHandler(() => ({ action: "deny" }));
    wc.on("will-navigate", event => event.preventDefault());
    const page = path.join(src, "settings.html");
    await win.loadFile(page);
    assert.equal(wc.getURL(), pathToFileURL(page).href);
    assert.deepEqual(failures, []);
    const run = code => wc.executeJavaScript(code);
    assert.equal(await run("typeof require"), "undefined");
    const read = () => run("window.companionPlugins.snapshot()");
    assert.equal((await read()).status, "disabled");
    async function until(code) {
      for (let i = 0; i < 150; i++) {
        if (await run(code)) return;
        await new Promise(resolve => setTimeout(resolve, 60));
      }
      throw new Error("Settings condition failed: " + code + " " + JSON.stringify(await read()));
    }
    const manager = "document.getElementById('settings-navigation-companion-plugins-tab')";
    const android = "document.getElementById('settings-navigation-companion-android-tab')";
    const toggle = "document.querySelector('#content [data-settings-focus-key=companion-toggle]')";
    await until("!!" + manager);
    await run(manager + ".click()");
    if (preview || capture) {
      // Keep only the plugin pages interactive. Never enable general settings writes.
      await wc.insertCSS('.sidebar-item:not([id^="settings-navigation-companion-"]) { display:none !important; }');
      await run(`(() => {
        document.title = 'Clawd · 插件试运行 · 隔离环境';
        document.addEventListener("keydown", event => {
          const tabs = [...document.querySelectorAll('.sidebar-item[id^="settings-navigation-companion-"]')];
          const current = tabs.indexOf(event.target);
          if (current < 0 || !["ArrowUp", "ArrowDown", "Home", "End"].includes(event.key)) return;
          event.preventDefault();
          event.stopImmediatePropagation();
          const next = event.key === "Home" ? 0 : event.key === "End" ? tabs.length - 1 :
            (current + (event.key === "ArrowDown" ? 1 : -1) + tabs.length) % tabs.length;
          tabs[next].focus();
        }, true);
      })()`);
      await until("!!" + toggle + " && !" + toggle + ".disabled");
      assert.equal(await run("document.getElementById('toastStack').childElementCount"), 0);
      if (preview) {
        const closed = new Promise(resolve => win.once("closed", resolve));
        win.show();
        await closed;
        host.stop();
        fs.writeFileSync(path.join(profile, "result"), "passed");
        return;
      }
    }
    async function screenshot(name) {
      if (!capture) return;
      await run("document.fonts.ready.then(() => new Promise(done => requestAnimationFrame(() => requestAnimationFrame(() => done(true)))))");
      const image = await wc.capturePage();
      assert.ok(!image.isEmpty());
      const output = path.join(profile, name + ".png");
      fs.writeFileSync(output, image.toPNG());
      console.log(output);
    }
    await screenshot("plugins");
    for (let cycle = 0; cycle < 2; cycle++) {
      await until("!!" + toggle + " && !" + toggle + ".disabled");
      await run(toggle + ".click()");
      await until("!!" + android);
      assert.equal((await read()).status, "running");
      await run(android + ".click()");
      if (cycle === 0) await screenshot("android");
      await run(toggle + ".click()");
      await until("!" + android + " && document.activeElement === " + manager);
      assert.equal((await read()).status, "disabled");
    }
    await run("window.companionPlugins.setEnabled(true)");
    await until("!!" + android);
    await run(android + ".click()");
    // Limit fault injection to the one named utility process in this test app.
    const children = app.getAppMetrics().filter(metric =>
      metric.type === "Utility" && metric.name === "Android Companion");
    assert.equal(children.length, 1);
    process.kill(children[0].pid);
    await until("!" + android + " && document.activeElement === " + manager);
    assert.equal((await read()).status, "error");
    await run(toggle + ".click()");
    await until("!!" + android);
    assert.equal((await read()).status, "running");
    host.stop();
    host.stop();
    const active = () => app.getAppMetrics().some(metric =>
      metric.type === "Utility" && metric.name === "Android Companion");
    for (let i = 0; i < 100 && active(); i++) {
      await new Promise(resolve => setTimeout(resolve, 50));
    }
    assert.equal(active(), false, "Plugin did not exit");
    fs.writeFileSync(path.join(profile, "result"), "passed");
    console.log("Electron " + process.versions.electron + " passed two cycles");
  }
  smoke().then(() => app.exit(0), error => {
    console.error(error);
    host.stop();
    app.exit(1);
  });
}
