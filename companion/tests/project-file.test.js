"use strict";

const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { projectRoot, projectFileReference, chooseProjectReference } = require("../host/project-file");

function fixture(t) {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), "clawd-project-file-"));
  const root = path.join(folder, "Atlas");
  const sibling = path.join(folder, "other", "Atlas");
  fs.mkdirSync(root);
  fs.mkdirSync(sibling, { recursive: true });
  const file = path.join(root, "sample.txt");
  const other = path.join(sibling, "sample.txt");
  fs.writeFileSync(file, "fixture");
  fs.writeFileSync(other, "other fixture");
  t.after(() => {
    fs.unlinkSync(file);
    fs.unlinkSync(other);
    fs.rmdirSync(sibling);
    fs.rmdirSync(path.dirname(sibling));
    fs.rmdirSync(root);
    fs.rmdirSync(folder);
  });
  return { root, file, other };
}

test("selects a relative path and rejects same-named sibling projects and directories", t => {
  const { root, file, other } = fixture(t);
  const canonical = projectRoot(root);
  assert.equal(projectFileReference(canonical, file), "sample.txt");
  assert.throws(() => projectFileReference(canonical, other), /inside the project/);
  assert.throws(() => projectFileReference(canonical, root), /inside the project/);
  const link = path.join(root, "outside");
  fs.symlinkSync(path.dirname(other), link, process.platform === "win32" ? "junction" : "dir");
  try { assert.throws(() => projectFileReference(canonical, path.join(link, "sample.txt")), /inside the project/); }
  finally { fs.unlinkSync(link); }
});

test("cancelled and stale selections do not show a path", async t => {
  const { root, file } = fixture(t);
  const messages = [];
  const app = { getLocale: () => "en" };
  let valid = true, cancelled = true;
  const dialog = {
    async showOpenDialog(_win, options) {
      assert.equal(options.defaultPath, projectRoot(root));
      return { canceled: cancelled, filePaths: [file] };
    },
    async showMessageBox(_win, options) { messages.push(options); },
  };
  await chooseProjectReference({}, { cwd: root }, () => valid, { app, dialog });
  cancelled = false;
  valid = false;
  await chooseProjectReference({}, { cwd: root }, () => valid, { app, dialog });
  assert.equal(messages.length, 0);
  valid = true;
  await chooseProjectReference({}, { cwd: root }, () => valid, { app, dialog });
  assert.match(messages[0].detail, /\n\nsample\.txt$/);
  assert.ok(!messages[0].detail.includes(root));
});
