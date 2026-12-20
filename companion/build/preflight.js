"use strict";

const path = require("node:path");
const { execFileSync, spawnSync } = require("node:child_process");
const { SHA, FILES, transform } = require("./index");

const project = path.resolve(__dirname, "../..");
const diffScopes = [...FILES, "agents/", "hooks/", "themes/", "src/server.js", "src/state.js",
  "src/permission.js", "src/theme-loader.js", "package.json", "package-lock.json"];
const git = args => execFileSync("git", args, {
  cwd: project, encoding: "utf8", maxBuffer: 16 * 1024 * 1024, windowsHide: true,
  stdio: ["ignore", "pipe", "pipe"],
});

function preflight(candidate) {
  if (typeof candidate !== "string" || !/^[0-9a-f]{40}$/.test(candidate)) {
    throw Error("Supply a full lowercase Git commit ID");
  }
  if (git(["cat-file", "-t", candidate]).trim() !== "commit") throw Error("Candidate must be a commit");
  const ancestry = spawnSync("git", ["merge-base", "--is-ancestor", SHA, candidate], {
    cwd: project, stdio: "ignore", windowsHide: true,
  });
  if (ancestry.status !== 0) throw Error("Cannot verify that the candidate descends from the pinned upstream");
  const changedPaths = git(["diff", "--name-only", "--no-renames", "-z", SHA, candidate, "--", ...diffScopes])
    .split("\0").filter(Boolean);
  const sources = Object.fromEntries(FILES.map(file => [file, git(["show", candidate + ":" + file])]));
  transform(sources, candidate, true);
  return { pinned: SHA, candidate, changedPaths, anchorsCompatible: true };
}

module.exports = { preflight };
if (require.main === module) {
  try {
    if (process.argv.length !== 3) throw Error("Usage: node companion/build/preflight.js <commit>");
    console.log(JSON.stringify(preflight(process.argv[2]), null, 2));
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
