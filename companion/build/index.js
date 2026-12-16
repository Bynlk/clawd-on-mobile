"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { execFileSync } = require("node:child_process");
const anchors = require("./anchors");

const SHA = "bb0f7767121baea962322d232a3181195fe49d43";
const FILES = ["src/main.js", "src/preload-settings.js", "src/settings-renderer.js", "src/settings.html"];
const project = path.resolve(__dirname, "../..");
const read = file => fs.readFileSync(file, "utf8");
const probe = file => read(path.join(__dirname, "probes", file));

function transform(sources, sha = SHA) {
  const output = {};
  const handlers = [anchors.main, anchors.preload, anchors.renderer, anchors.html];
  FILES.forEach((file, i) => {
    try {
      output[file] = handlers[i](sources[file], i === 1 ? probe("preload.js") : undefined);
    } catch (error) {
      throw new Error(sha + " " + file + ": " + error.message, { cause: error });
    }
  });
  output["src/companion/main.js"] = probe("main.js");
  output["src/companion/renderer.js"] = probe("renderer.js");
  return output;
}

function build() {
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
  const output = transform(Object.fromEntries(FILES.map(file => [file, read(path.join(original, file))])));
  const added = Object.keys(output).filter(file => !FILES.includes(file));
  const temp = path.join(run, "pending");
  const root = path.join(run, "enhanced");
  fs.cpSync(original, temp, { recursive: true });
  fs.mkdirSync(path.join(temp, "src", "companion"));
  for (const [file, data] of Object.entries(output)) {
    fs.writeFileSync(path.join(temp, file), data, { flag: added.includes(file) ? "wx" : "w" });
  }
  fs.renameSync(temp, root);
  return { root, original, sha: SHA, changed: [...FILES].sort(), added };
}

module.exports = { SHA, FILES, transform, build };
if (require.main === module) console.log(JSON.stringify(build(), null, 2));
