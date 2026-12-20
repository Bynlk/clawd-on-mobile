"use strict";

const { test } = require("node:test");
const assert = require("node:assert/strict");
const { execFileSync } = require("node:child_process");
const path = require("node:path");
const { SHA } = require("../build");
const { preflight } = require("../build/preflight");

test("the pinned upstream passes without changed files", () => {
  assert.deepEqual(preflight(SHA), { pinned: SHA, candidate: SHA, changedPaths: [], anchorsCompatible: true });
});

test("refuses revision expressions and the pre-pin upstream history", () => {
  assert.throws(() => preflight(SHA + "^"), /full lowercase Git commit ID/);
  const parent = execFileSync("git", ["rev-parse", SHA + "^"], {
    cwd: path.resolve(__dirname, "../.."), encoding: "utf8",
  }).trim();
  assert.throws(() => preflight(parent), /descends from the pinned upstream/);
});
