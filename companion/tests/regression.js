"use strict";

// Run the same unmodified upstream tests on either archived source tree.
const fs = require("node:fs");
const path = require("node:path");
const { spawnSync } = require("node:child_process");
const root = path.resolve(process.argv[2]);
const scratch = path.join(__dirname, "../.work");
fs.mkdirSync(scratch, { recursive: true });
const home = fs.mkdtempSync(path.join(scratch, "regression-"));
const files = [
  "preload-settings", "settings-renderer-browser-env", "settings-icons",
  "settings-tabs-split", "settings-choice-inventory", "settings-mobile-consent",
  "settings-mobile-reset", "main-feishu-approval-platform", "state-session-snapshot",
  "theme-loader", "theme-loader-validate-shape", "mobile-pwa-i18n",
  "pwa-device-credentials", "pwa-permission-banner", "pwa-icon-canonicalization",
  "permission-mobile-observation", "codex-queue-delivery",
];
const result = spawnSync(process.execPath, [
  "--test", "--test-timeout=120000", ...files.map(name => "test/" + name + ".test.js"),
], {
  cwd: root, stdio: "inherit",
  env: {
    ...process.env, HOME: home, USERPROFILE: home, APPDATA: home, LOCALAPPDATA: home,
    TMP: home, TEMP: home, TMPDIR: home, CLAUDE_CONFIG_DIR: home, CODEX_HOME: home,
  },
});
if (result.error) throw result.error;
process.exitCode = result.status ?? 1;
