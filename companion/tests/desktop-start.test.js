"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { prepareDesktop, launchOptions, sourceKey } = require("../desktop");
const { spawnSync } = require("node:child_process");

test("a second Windows launcher does not share an open desktop profile", { skip: process.platform !== "win32" }, () => {
  const work = path.resolve(__dirname, "../.work");
  fs.mkdirSync(work, { recursive: true });
  const file = fs.openSync(path.join(work, "desktop.lock"), "a");
  try {
    const result = spawnSync("powershell.exe", ["-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
      path.resolve(__dirname, "../desktop.ps1"), "-PrepareOnly"], { encoding: "utf8", timeout: 15000, windowsHide: true });
    assert.equal(result.status, 1);
    assert.match(result.stderr, /already starting or running/);
  } finally {
    fs.closeSync(file);
  }
});

test("complete desktop adopts a finished build once and rejects incomplete or changed files", t => {
  const runtime = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-desktop-"));
  t.after(() => fs.rmSync(runtime, { recursive: true, force: true }));
  let builds = 0;
  const build = ({ host }) => {
    assert.equal(host, true);
    builds++;
    const root = fs.mkdtempSync(path.join(runtime, "fixture-"));
    fs.mkdirSync(path.join(root, "src/companion"), { recursive: true });
    fs.writeFileSync(path.join(root, "src/main.js"), "main");
    fs.writeFileSync(path.join(root, "src/companion/main.js"), "companion");
    fs.writeFileSync(path.join(root, "package.json"), JSON.stringify({ main: "src/main.js" }));
    return { root };
  };
  const key = sourceKey();
  assert.match(key, /^[0-9a-f]{64}$/);
  const first = prepareDesktop(runtime, key, build);
  assert.equal(prepareDesktop(runtime, key, build), first);
  assert.equal(builds, 1);
  const second = prepareDesktop(runtime, "a".repeat(64), build);
  assert.notEqual(second, first);
  assert.throws(() => prepareDesktop(runtime, "../bad", build));
  fs.writeFileSync(path.join(first, "src/main.js"), "changed");
  assert.throws(() => prepareDesktop(runtime, key, build), /damaged/);
  assert.equal(fs.readFileSync(path.join(first, "src/main.js"), "utf8"), "changed");
  fs.unlinkSync(path.join(second, "src/companion/main.js"));
  assert.throws(() => prepareDesktop(runtime, "a".repeat(64), build), /damaged/);
});

test("isolation excludes user data, launch modifiers and service credentials", () => {
  const profile = path.resolve("isolated desktop profile");
  const env = { USERPROFILE: "user", APPDATA: "daily", CODEX_HOME: "personal", NODE_OPTIONS: "--inspect",
    ELECTRON_RUN_AS_NODE: "1", CLAWD_REGISTER_PROTOCOL_DEV: "1", OPENAI_API_KEY: "fixture", SystemRoot: "C:\\Windows" };
  const root = path.resolve("app with spaces");
  const isolated = launchOptions(root, profile, env, true);
  assert.equal(isolated.env.USERPROFILE, profile);
  assert.equal(isolated.env.APPDATA, profile);
  assert.equal(isolated.env.CODEX_HOME, path.join(profile, ".codex"));
  assert.equal(isolated.env.OPENAI_API_KEY, undefined);
  assert.ok(isolated.args.includes("--user-data-dir=" + profile));
  const normal = launchOptions(root, profile, env, false);
  assert.equal(normal.env.USERPROFILE, "user");
  assert.equal(normal.env.CODEX_HOME, "personal");
  assert.ok(normal.args.includes(root));
  for (const item of [normal, isolated]) {
    assert.ok(item.args.includes("--open-settings-window"));
    assert.equal(item.env.NODE_OPTIONS, undefined);
    assert.equal(item.env.CLAWD_REGISTER_PROTOCOL_DEV, undefined);
    assert.equal(item.env.ELECTRON_RUN_AS_NODE, undefined);
  }
  assert.equal(env.ELECTRON_RUN_AS_NODE, "1");
});
