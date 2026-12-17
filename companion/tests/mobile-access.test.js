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

test("a notice and a live question have the same anonymous projection and cannot authorize decisions", () => {
  const session = { id: "opaque", agentId: "codex", badge: "running", updatedAt: 42 };
  const read = (extra, entries = [], enabled = true) =>
    summaries({ sessions: [{ ...session, ...extra }] }, enabled, entries);
  const notice = read({ lastEvent: { rawEvent: "Notification", body: "private" } });
  assert.equal(notice[0].activity, "attention");
  const pending = { sessionId: session.id, question: "private", tool: "private", res: {} };
  for (const rawEvent of ["PermissionRequest", "CodexUserInputRequest", "Elicitation"]) {
    assert.deepEqual(read({ lastEvent: { rawEvent } }), notice);
  }
  assert.deepEqual(read({ pendingAttention: true }), notice);
  assert.deepEqual(read({}, [pending]), notice);
  assert.deepEqual(read({}, [pending], false), read({}, [], false));
  assert.equal(read({}, [{ ...pending, res: { writableEnded: true } }])[0].activity, "running");
  assert.equal(read({ badge: "interrupted" })[0].activity, "interrupted");
  assert.deepEqual(Object.keys(notice[0]).sort(), ["activity", "agent", "id", "project", "title", "updatedAtMillis"]);
  for (const op of ["approve", "deny", "answer"]) {
    assert.throws(() => control({ op, id: "a".repeat(32), sessionId: notice[0].id }));
  }
});

test("live requests override done, isolate scoped threads and never disclose the request", () => {
  const base = { agentId: "codex", rawSessionId: "codex:thread", cwd: "C:\\private\\app", badge: "done" };
  const snapshot = { sessions: [
    { ...base, id: "local" },
    { ...base, id: "remote", host: "server", profileId: "remote" },
    { ...base, id: "wsl", platform: "wsl", wslDistro: "Ubuntu" },
    { ...base, id: "claude", agentId: "claude-code" },
    { ...base, id: "other", rawSessionId: "other", cwd: "D:\\private\\app" },
  ] };
  const p = { agentId: "codex", sessionId: "remote", rawSessionId: "thread",
    toolInput: { command: "private" }, questions: ["private"] };
  const flags = entries => summaries(snapshot, true, entries).map(row => row.activity);
  assert.deepEqual(flags([p]), ["done", "attention", "done", "done", "done"]);
  assert.deepEqual(flags([{ ...p, sessionId: "missing", wslDistro: "Ubuntu" }]),
    ["done", "done", "attention", "done", "done"]);
  assert.deepEqual(flags([{ ...p, sessionId: "missing" }]), ["attention", "done", "done", "done", "done"]);
  assert.deepEqual(summaries(snapshot, false, [p]), summaries(snapshot));
  assert.doesNotMatch(JSON.stringify(summaries(snapshot, true, [p])), /private|thread|command|questions/);
  assert.deepEqual(flags([]), Array(5).fill("done"));
});

test("live markers and native questions outrank badges until resolved", () => {
  const snapshot = { sessions: [
    { id: "a", badge: "done", pendingAttention: true },
    { id: "b", badge: "interrupted", effectiveState: "notification" },
    { id: "c", badge: "done", state: "notification" },
    { id: "d", badge: "running", lastEvent: { rawEvent: "Stop" } },
  ] };
  const entries = [{ sessionId: "a", isCodexNotify: true }, { sessionId: "d", isClaudeTurnAskNotify: true }];
  assert.deepEqual(summaries(snapshot, true, entries).map(row => row.activity), Array(4).fill("attention"));
  assert.equal(summaries(snapshot, true, [])[3].activity, "running");
});

test("closed responses and mismatched Codex profiles never mark a session pending", () => {
  const snapshot = { sessions: [
    { id: "a", agentId: "codex", badge: "done" },
    { id: "b", agentId: "codex", badge: "done", codexProfileId: "extra" },
  ] };
  const entries = [
    { sessionId: "a", res: { destroyed: true } },
    { sessionId: "a", res: { writableEnded: true } },
    { sessionId: "a", codexProfileId: "extra" },
    { sessionId: "b" },
  ];
  assert.deepEqual(summaries(snapshot, true, entries).map(row => row.activity), ["done", "done"]);
  entries.push({ sessionId: "b", codexProfileId: "extra", isCodexUserInputNotify: true });
  assert.deepEqual(summaries(snapshot, true, entries).map(row => row.activity), ["done", "attention"]);
});
