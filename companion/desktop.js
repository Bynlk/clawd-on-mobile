"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { createHash } = require("node:crypto");
const { spawnSync } = require("node:child_process");
const { SHA, build } = require("./build");

function digest(files, root) {
  const hash = createHash("sha256");
  for (const name of files.sort()) {
    const data = fs.readFileSync(path.join(root, name));
    hash.update(JSON.stringify([name, data.length])).update(data);
  }
  return hash.digest("hex");
}

function sourceKey() {
  const inputs = ["build", "host", "plugins/android", "relay", "sdk"].flatMap(folder =>
    fs.readdirSync(path.join(__dirname, folder), { withFileTypes: true })
      .filter(item => item.isFile() && /\.(?:js|json)$/.test(item.name))
      .map(item => path.join(folder, item.name)));
  return digest(inputs, __dirname);
}

function verifyTree(root) {
  const files = [];
  function walk(parent) {
    for (const entry of fs.readdirSync(path.join(root, parent), { withFileTypes: true })) {
      const name = path.join(parent, entry.name);
      if (entry.isDirectory()) walk(name);
      else if (entry.isFile()) files.push(name);
      else throw Error("Unexpected desktop entry");
    }
  }
  if (!fs.lstatSync(root).isDirectory()) throw Error("Expected desktop directory");
  walk("");
  for (const item of ["package.json", "src/main.js", "src/companion/main.js"]) {
    if (!files.includes(path.normalize(item))) throw Error("Incomplete desktop build");
  }
  return digest(files, root);
}

function prepareDesktop(runtime, key, assemble = build) {
  if (!path.isAbsolute(runtime) || !/^[0-9a-f]{64}$/.test(key)) throw Error("Invalid build path");
  const root = path.join(runtime, "desktop-" + key);
  const receipt = root + ".sha256";
  if (fs.existsSync(receipt) || fs.existsSync(root)) {
    try {
      if (fs.readFileSync(receipt, "utf8") === verifyTree(root)) return root;
    } catch { /* Leave the failed copy intact. */ }
    throw Error("Desktop copy damaged. Close Clawd and rename the affected directory and its .sha256 file: " + root);
  }
  const source = assemble({ host: true }).root;
  const expected = verifyTree(source);
  fs.mkdirSync(root);
  fs.cpSync(source, root, { recursive: true, force: false, errorOnExist: true });
  if (verifyTree(root) !== expected) throw Error("Desktop file verification failed");
  fs.writeFileSync(receipt, expected, { flag: "wx", flush: true });
  return root;
}

function launchOptions(root, profile, parent, smoke) {
  const args = ["--user-data-dir=" + profile, "--disable-background-networking"];
  let env;
  if (smoke) {
    env = { HOME: profile, USERPROFILE: profile, APPDATA: profile, LOCALAPPDATA: profile, TEMP: profile,
      TMP: profile, TMPDIR: profile, CODEX_HOME: path.join(profile, ".codex"), CLAUDE_CONFIG_DIR: path.join(profile, ".claude"),
      SystemRoot: parent.SystemRoot, WINDIR: parent.SystemRoot, PATH: path.join(parent.SystemRoot, "System32") };
    args.push(path.join(__dirname, "tests/desktop-smoke.js"), "--clawd-check-root=" + root);
  } else {
    env = { ...parent };
    for (const key of Object.keys(env)) {
      if (/^(?:ELECTRON_RUN_AS_NODE|ELECTRON_OVERRIDE_DIST_PATH|NODE_OPTIONS|NODE_PATH|CLAWD_REGISTER_PROTOCOL_DEV|CLAWD_PAIR_DIAGNOSTIC)$/i.test(key)) {
        delete env[key];
      }
    }
    args.push(root);
  }
  args.push("--open-settings-window");
  return { env, args };
}

module.exports = { sourceKey, prepareDesktop, launchOptions };

if (require.main === module) {
  const mode = process.argv[2];
  if (process.platform !== "win32" || !["--open", "--smoke", "--prepare"].includes(mode)) throw Error("Expected Windows desktop mode");
  const phoneHost = process.argv[3];
  const checkHandoff = process.argv[4] === "--handoff";
  if (checkHandoff && !phoneHost) throw Error("Expected a private phone verification address");
  if (phoneHost && (mode !== "--smoke" || !require("./host/mobile").interfaces().includes(phoneHost))) {
    throw Error("Expected a local private IPv4 address for phone verification");
  }
  const work = path.join(__dirname, ".work");
  const runtime = path.join(work, "runtime-" + SHA);
  const executable = require(path.join(runtime, "node_modules/electron"));
  const root = prepareDesktop(runtime, sourceKey());
  if (mode === "--prepare") {
    console.log("Desktop ready: " + root);
  } else {
    const smoke = mode === "--smoke";
    const profile = smoke ? fs.mkdtempSync(path.join(work, "desktop-check-")) : path.join(work, "desktop-user");
    fs.mkdirSync(profile, { recursive: true });
    if (phoneHost) console.log("Phone check: " + path.basename(profile));
    for (let index = 0; index < (smoke ? 2 : 1); index++) {
      const { args, env } = launchOptions(root, profile, process.env, smoke);
      if (phoneHost) args.push("--clawd-check-phone=" + phoneHost);
      if (checkHandoff) args.push("--clawd-check-handoff");
      const child = spawnSync(executable, args, { env, cwd: root, windowsHide: true, stdio: "inherit",
        timeout: phoneHost ? 260000 : smoke ? 65000 : 0 });
      if (phoneHost) fs.rmSync(path.join(profile, "pair.gif"), { force: true });
      if (child.error) throw child.error;
      if (child.status !== 0) throw Error("Clawd exited with status " + child.status);
      if (smoke && !fs.existsSync(path.join(profile, "verified-" + index))) throw Error("Missing startup verification");
    }
    if (smoke) console.log("Two full desktop launches and persistent pairing identity verified");
  }
}
