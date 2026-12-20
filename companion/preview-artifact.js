"use strict";

const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { execFileSync } = require("node:child_process");
const { createHash } = require("node:crypto");
const { sourceKey } = require("./desktop");
const { SHA } = require("./build");

const project = path.dirname(__dirname);
const git = args => execFileSync("git", args, { cwd: project, encoding: "utf8", windowsHide: true });
const inputs = ["Start-Clawd-Mobile.cmd", "companion/build", "companion/host", "companion/plugins",
  "companion/sdk", "companion/relay", "companion/android", "companion/desktop.js",
  "companion/desktop.ps1", "companion/preview.ps1"];

async function apkDigest(file) {
  if (!fs.lstatSync(file).isFile()) throw Error("Expected an APK file");
  const hash = createHash("sha256");
  for await (const chunk of fs.createReadStream(file)) hash.update(chunk);
  return hash.digest("hex");
}

async function describe(apk) {
  if (git(["status", "--porcelain", "--", ...inputs]).trim()) {
    throw Error("Commit or restore changes to the desktop and Android source before recording the preview");
  }
  return { version: 1, revision: git(["rev-parse", "HEAD"]).trim(), upstream: SHA,
    desktopSource: sourceKey(), apkSha256: await apkDigest(apk) };
}

function verify(record, current) {
  assert.deepEqual(record, current, "Preview record does not match the checkout and APK");
}

module.exports = { apkDigest, verify };
if (require.main === module) {
  (async () => {
    const [mode, apk, record, extra] = process.argv.slice(2);
    if (extra !== undefined || !apk || (mode === "record" ? record !== undefined : mode !== "verify" || !record)) {
      throw Error("Usage: node companion/preview-artifact.js record <apk> | verify <apk> <record.json>");
    }
    const current = await describe(apk);
    if (mode === "record") {
      console.log(JSON.stringify(current, null, 2));
    } else {
      if (fs.statSync(record).size > 4096) throw Error("Preview record is too large");
      verify(JSON.parse(fs.readFileSync(record, "utf8")), current);
      console.log("Preview record verified");
    }
  })().catch(error => { console.error(error.message); process.exitCode = 1; });
}
