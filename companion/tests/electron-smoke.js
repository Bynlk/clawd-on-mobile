"use strict";

// Run with Node and a local, upstream-pinned Electron installation.
// Never load the upstream main process, hook installers or user preferences.
const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");
const { pathToFileURL } = require("node:url");

const journey = process.env.CLAWD_LAN_JOURNEY;
const preview = process.argv.includes("--preview");
const capture = process.argv.includes("--capture");
const recording = process.argv.includes("--pet-record");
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
  if (journey) {
    env.CLAWD_LAN_JOURNEY = journey;
    if (process.env.CLAWD_TEST_CLAUDE) {
      env.CLAWD_TEST_CLAUDE = process.env.CLAWD_TEST_CLAUDE;
      env.CLAUDE_CONFIG_DIR = JSON.parse(env.CLAWD_TEST_CLAUDE).cwd;
      fs.writeFileSync(path.join(journey, "claude"), "");
    }
    if (process.env.CLAWD_TEST_THREAD) {
      env.CLAWD_TEST_THREAD = process.env.CLAWD_TEST_THREAD;
      fs.writeFileSync(path.join(journey, "codex"), "");
    }
    env.CODEX_HOME = path.join(profile, ".codex");
    env.CLAWD_TEST_CODEX = process.env.CLAWD_TEST_CODEX || "codex.exe";
  }
  if (recording) {
    assert.ok(!preview && !capture && !journey);
    env.CLAWD_PET_ADDRESS = process.env.CLAWD_PET_ADDRESS;
    env.CLAWD_PET_RUN = fs.mkdtempSync(path.resolve(__dirname, "../.work/motion-"));
    console.log("Pet recording controls: " + env.CLAWD_PET_RUN);
  }
  const result = spawnSync(executable, ["--user-data-dir=" + profile, "--disable-background-networking",
    __filename, ...process.argv.slice(3), root], { cwd: profile, env, windowsHide: true, timeout: preview ? 0 : recording ? 1860000 : journey ? 120000 : 45000, stdio: "inherit" });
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
    let badge = "running";
    const fixture = recording ? require("./pet-record")(profile, src)
      : journey && require("./journey-thread")(profile, src, () => badge);
    host.start({ ipcMain, getSettingsWindow: () => win,
      profile: preview ? path.resolve(__dirname, "../.work/preview-android") : undefined,
      confirmReply: journey ? async (_window, item) => {
        assert.equal(item.reply.text, "Isolated reply");
        return true;
      } : undefined,
      ...fixture?.options });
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
      throw new Error("Settings condition failed: " + code + " " + (await read()).status);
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
      if (recording) {
        try { await fixture.run(run, read); }
        finally { host.stop(); fixture.close(); }
        fs.writeFileSync(path.join(profile, "result"), "passed");
        return;
      }
      if (cycle === 0) await screenshot("android");
      if (cycle === 0 && journey) {
        const action = prefix => "document.querySelector('[data-settings-focus-key^=lan-" + prefix + "]')";
        async function click(prefix) {
          await until("!!" + action(prefix));
          await run(action(prefix) + ".click()");
        }
        await click("start-");
        await click("invite");
        const qr = `document.querySelector('#content img[src^="data:image/gif"]')`;
        await until(qr + "?.naturalWidth > 0");
        const gif = await run(qr + ".src");
        const tmp = path.join(journey, "qr.part");
        fs.writeFileSync(tmp, Buffer.from(gif.split(",")[1], "base64"), { flag: "wx", mode: 0o600 });
        fs.renameSync(tmp, path.join(journey, "qr.gif"));
        async function waitFor(check) {
          for (let i = 0; i < 600; i++) {
            if (fs.existsSync(path.join(journey, "failed"))) throw Error("Kotlin test stopped");
            if (await check()) return;
            await new Promise(resolve => setTimeout(resolve, 100));
          }
          throw Error("Desktop pairing step timed out");
        }
        await waitFor(async () => (await read()).lan?.devices?.length === 1);
        assert.equal((await read()).lan.invite, null);
        assert.equal((await read()).lan.devices[0].allowed, false);
        const identity = (await read()).lan;
        assert.match(identity.devices[0].code, /^[a-f0-9]{12}$/);
        const persisted = fs.readFileSync(path.join(profile, "companion/android/lan.json"), "utf8");
        assert.doesNotMatch(persisted, /PRIVATE KEY|Android JVM/);
        // Restart the actual utility process before granting access.
        await run(toggle + ".click()");
        await until("!" + android);
        await run(toggle + ".click()");
        await until("!!" + android);
        await run(android + ".click()");
        await click("start-");
        await waitFor(async () => (await read()).lan?.running);
        assert.equal((await read()).lan.pin, identity.pin);
        assert.equal((await read()).lan.devices[0].code, identity.devices[0].code);
        await click("grant-");
        await waitFor(() => fs.existsSync(path.join(journey, "synced")));
        await click("activity-");
        await waitFor(() => fs.existsSync(path.join(journey, "running")));
        badge = "done";
        await waitFor(() => fs.existsSync(path.join(journey, "finished")));
        await click("chat-");
        await click("write-");
        fixture.setPending(true);
        await waitFor(() => fs.existsSync(path.join(journey, "blocked")));
        fixture.setPending(false);
        await waitFor(() => fs.existsSync(path.join(journey, "resumed")));
        fixture.setPending(true);
        await click("activity-");
        await waitFor(() => fs.existsSync(path.join(journey, "hidden")));
        fixture.setPending(false);
        await click("end-");
        await click("choose-");
        await click("review-");
        await waitFor(() => fs.existsSync(path.join(journey, "shown")));
        assert.doesNotMatch(JSON.stringify(await read()), /Isolated reply/);
        await click("clear-");
        await waitFor(() => fs.existsSync(path.join(journey, "cleared")));
        await click("read-");
        await waitFor(() => fs.existsSync(path.join(journey, "history")));
        fixture.append("New reply");
        await waitFor(() => fs.existsSync(path.join(journey, "updated")));
        await click("write-");
        await waitFor(() => fs.existsSync(path.join(journey, "sent")));
        fixture.check();
        await click("end-");
        await waitFor(() => fs.existsSync(path.join(journey, "ended")));
        if (process.env.CLAWD_TEST_CLAUDE || process.env.CLAWD_TEST_THREAD) {
          const previous = (await read()).targets[0].id;
          fixture.switchToLive();
          await waitFor(async () => (await read()).targets.some(t => t.id !== previous));
          await until(action("write-") + "?.dataset.settingsFocusKey.endsWith('" + (await read()).targets[0].id + "')");
          await click("write-");
          await waitFor(() => fs.existsSync(path.join(journey, "received")));
          console.log("Live CLI: read real transcript, sent to existing isolated session, observed loopback reply");
        }
        await click("revoke-");
        await click("revoke-");
        await waitFor(() => fs.existsSync(path.join(journey, "done")));
        assert.equal((await read()).lan.devices.length, 0);
        await click("stop");
        await waitFor(async () => !(await read()).lan.running);
        console.log("LAN: paired, checked pending with activity visible and hidden, resumed sending, shared and cleared reply, paged history, observed append, verified deduplication, revoked and stopped");
      }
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
