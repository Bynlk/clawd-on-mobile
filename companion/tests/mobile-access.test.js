"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { summaries, control } = require("../host/mobile");
const { profileCodec } = require("../plugins/android/codec");
const { profileKey } = require("../host/profile");

test("renderer cannot supply data, profile keys or non-local interfaces", () => {
  for (const op of ["sessions", "pair", "exec", "start", "grant", "revoke"]) {
    assert.throws(() => control({ op, host: "0.0.0.0", id: "not-a-device" }));
  }
  assert.deepEqual(control({ op: "invite", profileKey: "unsafe" }), { op: "invite" });
  assert.throws(() => control({ op: "grant", id: "a".repeat(32), allowed: "false" }));
});

test("desktop projection drops prompts, hidden sessions and full paths", () => {
  const entry = { agentId: "codex", id: "raw-private-sid", sessionTitle: "private prompt",
    cwd: "C:\\private\\Folder", host: "private-host", updatedAt: 1234, recentEvents: ["private event"] };
  const snapshot = { sessions: [entry, { ...entry, host: "other" }, { ...entry, headless: true },
    { ...entry, hiddenFromHud: true }, { ...entry, state: "sleeping" }] };
  const rows = summaries(snapshot);
  assert.equal(rows.length, 2);
  assert.notEqual(rows[0].id, rows[1].id);
  assert.equal(rows[0].project, "Folder");
  assert.equal(rows[0].updatedAtMillis, 1234);
  assert.doesNotMatch(JSON.stringify(rows), /private/);
  assert.deepEqual(rows, summaries(snapshot));
});

test("desktop identity fails closed without secure storage or on tampering", () => {
  assert.throws(() => profileKey(null, { isEncryptionAvailable: () => false }), /unavailable/);
  assert.throws(() => profileKey(null, { isEncryptionAvailable: () => true,
    getSelectedStorageBackend: () => "basic_text" }), /unavailable/);
  const codec = profileCodec("01".repeat(32));
  const encoded = codec.encode("sensitive");
  assert.notEqual(encoded, codec.encode("sensitive"));
  assert.equal(codec.decode(encoded), "sensitive");
  assert.throws(() => profileCodec("02".repeat(32)).decode(encoded));
  const bytes = Buffer.from(encoded, "base64");
  bytes[20] ^= 1;
  assert.throws(() => codec.decode(bytes.toString("base64")));
});

test("latest event is a coarse attention flag, gated separately from summary access", () => {
  const snapshot = { sessions: [
    { id: "a", badge: "running", lastEvent: { rawEvent: "PermissionRequest", command: "private" } },
    { id: "b", badge: "done", lastEvent: { rawEvent: "Notification" } },
    { id: "c", badge: "interrupted" },
    { id: "d", badge: "running" },
    { id: "e", badge: "idle" },
    { id: "f", badge: "private" },
  ] };
  assert.ok(summaries(snapshot).every(row => !("activity" in row)));
  const rows = summaries(snapshot, true);
  assert.deepEqual(rows.map(row => row.activity), ["attention", "done", "interrupted", "running", "idle", undefined]);
  assert.doesNotMatch(JSON.stringify(rows), /private|PermissionRequest|Notification/);
  assert.throws(() => control({ op: "activity", id: "a".repeat(32), allowed: "false" }));
});
