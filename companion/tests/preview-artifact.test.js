"use strict";

const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { apkDigest, verify } = require("../preview-artifact");

test("checks the APK bytes and desktop source independently", async t => {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-preview-"));
  const file = path.join(root, "preview.apk");
  t.after(() => {
    fs.unlinkSync(file);
    fs.rmdirSync(root);
  });
  fs.writeFileSync(file, "fixture");
  const current = { version: 1, revision: "revision", upstream: "pinned", desktopSource: "source",
    apkSha256: await apkDigest(file) };
  verify({ ...current }, current);
  fs.appendFileSync(file, "changed");
  const changedDigest = await apkDigest(file);
  assert.throws(() => verify(current, { ...current, apkSha256: changedDigest }), /does not match/);
  assert.throws(() => verify({ ...current, desktopSource: "other" }, current), /does not match/);
  assert.throws(() => verify(null, current), /does not match/);
});
