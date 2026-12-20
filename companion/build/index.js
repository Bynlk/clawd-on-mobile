"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { execFileSync } = require("node:child_process");
const anchors = require("./anchors");
const finalize = require("./finalize");

const SHA = "bb0f7767121baea962322d232a3181195fe49d43";
const FILES = ["src/main.js", "src/preload-settings.js", "src/settings-renderer.js", "src/settings.html"];
const project = path.resolve(__dirname, "../..");
const read = file => fs.readFileSync(file, "utf8");
const hostFiles = ["host/runtime.js", "host/chat.js", "host/history.js", "host/claude.js", "host/delivery.js", "host/mobile.js", "host/replies.js", "host/profile.js", "host/mobile-questions.js", "host/approval-binding.js", "host/approval-inbox.js", "plugins/android/codec.js", "plugins/android/lan.js", "plugins/android/lan-deps.js", "sdk/lifecycle.js", "plugins/android/manifest.json", "plugins/android/index.js"];
hostFiles.push("host/read-approval.js");
hostFiles.push("host/codex-managed.js");
hostFiles.push("host/plugin-preview.js");
hostFiles.push("host/project-file.js");
hostFiles.push("plugins/android/relay-history.js");
hostFiles.push("relay/server.js", "relay/client.js", "relay/files.js", "relay/desktop-config.js", "relay/desktop.js");

function transform(sources, sha = SHA, host = false) {
  const entry = file => read(path.join(__dirname, host ? "../host" : "probes", file));
  const output = {};
  const handlers = [anchors.main, anchors.preload, anchors.renderer, anchors.html];
  FILES.forEach((file, i) => {
    try {
      output[file] = handlers[i](sources[file], i === 1 ? entry("preload.js") : host);
    } catch (error) {
      throw new Error(sha + " " + file + ": " + error.message, { cause: error });
    }
  });
  output["src/companion/main.js"] = entry("main.js");
  output["src/companion/renderer.js"] = entry("renderer.js");
  if (host) {
    output["src/companion/renderer.js"] += "\n" + entry("lan-panel.js");
    for (const file of hostFiles) output["src/companion/" + file] = read(path.join(__dirname, "..", file));
  }
  return output;
}

function build({ host = false } = {}) {
  const base = path.join(__dirname, ".work");
  fs.mkdirSync(base, { recursive: true });
  const run = fs.mkdtempSync(path.join(base, "build-"));
  const original = path.join(run, "original");
  const archive = path.join(run, "snapshot.tar");
  fs.mkdirSync(original);
  execFileSync("git", ["-c", "core.autocrlf=false", "archive", "--format=tar", "-o", archive, SHA],
    { cwd: project });
  execFileSync("tar", ["-xf", archive, "-C", original]);
  fs.unlinkSync(archive);
  const output = transform(Object.fromEntries(FILES.map(file => [file, read(path.join(original, file))])), SHA, host);
  const added = Object.keys(output).filter(file => !FILES.includes(file));
  const temp = path.join(run, "pending");
  const root = path.join(run, "enhanced");
  fs.cpSync(original, temp, { recursive: true });
  fs.mkdirSync(path.join(temp, "src", "companion"));
  for (const [file, data] of Object.entries(output)) {
    fs.mkdirSync(path.dirname(path.join(temp, file)), { recursive: true });
    fs.writeFileSync(path.join(temp, file), data, { flag: added.includes(file) ? "wx" : "w" });
  }
  if (host) {
    const vendor = path.join(temp, "src/companion/plugins/android/vendor");
    for (const folder of ["node-forge/lib", "node-forge/package.json", "node-forge/LICENSE",
      "qrcode-generator/dist/qrcode.js", "qrcode-generator/package.json"]) {
      fs.cpSync(path.join(__dirname, "node_modules", folder), path.join(vendor, folder), { recursive: true });
    }
    added.push("src/companion/plugins/android/vendor/");
  }
  finalize(temp, root);
  return { root, original, sha: SHA, changed: [...FILES].sort(), added };
}

module.exports = { SHA, FILES, transform, build };
if (require.main === module) console.log(JSON.stringify(build({ host: process.argv.includes("--host") }), null, 2));
