"use strict";

const { test } = require("node:test");
const assert = require("node:assert/strict");
const { parseManifestPreview } = require("../host/plugin-preview");
const sample = { api: 1, id: "local-card", version: "1.0.0", name: "Local preview",
  description: "Local display", permissions: [], settings: [{ label: "Sample", text: "<b>literal</b>" }] };
const parse = value => parseManifestPreview(Buffer.from(JSON.stringify(value)));

test("accepts read-only text without interpreting markup", () => {
  assert.deepEqual(parse(sample), sample);
});

test("rejects execution and permission fields, invalid names and oversized files", () => {
  for (const invalid of [{ entry: "index.js" }, { permissions: ["network"] }, { id: "android" },
    { name: "hidden\u202e" }, { settings: Array(9).fill(sample.settings[0]) },
    { settings: [{ ...sample.settings[0], action: "link" }] }]) {
    assert.throws(() => parse({ ...sample, ...invalid }), /Invalid preview manifest/);
  }
  assert.throws(() => parseManifestPreview(Buffer.alloc(8193)), /Invalid preview manifest/);
});
