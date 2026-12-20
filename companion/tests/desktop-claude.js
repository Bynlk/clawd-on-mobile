"use strict";

// Opt-in only. The production launcher never starts an agent or sets these flags.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { execFileSync, spawnSync } = require("node:child_process");
const { SHA } = require("../build");
const { prepareDesktop, sourceKey, launchOptions } = require("../desktop");
const host = process.argv[2];
const mode = process.argv[3] ?? "allow";
const external = process.argv[4] === "--phone";
assert.equal(process.platform, "win32");
assert.ok(require("../host/mobile").interfaces().includes(host));
assert.ok(["allow", "deny", "question"].includes(mode));
const work = path.resolve(__dirname, "../.work");
const runtime = path.join(work, "runtime-" + SHA);
const electron = require(path.join(runtime, "node_modules/electron"));
const root = prepareDesktop(runtime, sourceKey());
const cli = process.env.COMPANION_CLAUDE_BIN || path.join(process.env.APPDATA, "npm/node_modules/@anthropic-ai/claude-code/bin/claude.exe");
assert.ok(path.isAbsolute(cli) && fs.statSync(cli).isFile());
const locate = name => execFileSync("where.exe", [name], { windowsHide: true, encoding: "utf8" }).trim().split(/\r?\n/)[0];
const profile = fs.mkdtempSync(path.join(work, "desktop-check-"));
const config = path.join(profile, ".claude");
fs.mkdirSync(config);
fs.writeFileSync(path.join(config, "settings.json"), JSON.stringify({ permissions: { ask: ["Read"] } }));
const { args, env } = launchOptions(root, profile, process.env, true);
Object.assign(env, { CLAWD_TEST_PYTHON: locate("python.exe"), CLAWD_TEST_CLAUDE: cli,
  CLAWD_TEST_HOOK_PATH: [env.PATH, path.join(env.PATH, "WindowsPowerShell/v1.0"),
    path.dirname(process.execPath), path.dirname(locate("pwsh.exe"))].join(path.delimiter) });
if (!external) {
  env.CLAWD_TEST_JAVA = locate("java.exe");
  const cache = path.join(work, "android/gradle/caches/modules-2/files-2.1/com.google.zxing/core/3.5.3");
  const jar = fs.readdirSync(cache).map(name => path.join(cache, name, "core-3.5.3.jar")).find(fs.existsSync);
  assert.ok(jar, "Build the Android app once to populate the ZXing cache");
  env.CLAWD_TEST_ZXING = jar;
}
args.push("--clawd-check-phone=" + host, "--clawd-check-claude=" + mode);
if (external) args.push("--clawd-external-phone");
console.log("Full Claude desktop check:", path.basename(profile));
const child = spawnSync(electron, args, { env, cwd: root, windowsHide: true, stdio: "inherit", timeout: 310000 });
fs.rmSync(path.join(profile, "pair.gif"), { force: true });
fs.rmSync(path.join(profile, "confirm"), { force: true });
if (child.error) throw child.error;
assert.equal(child.status, 0);
assert.equal(fs.readFileSync(path.join(profile, "decision-ok"), "utf8"), mode);
console.log("Verified full desktop Claude decision:", mode);
