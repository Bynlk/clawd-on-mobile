"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { createHistory } = require("../host/history");

const uuid = "01234567-abcd-4321-9876-abcdefabcdef";
const timestamp = "2026-11-28T12:15:15.000Z";
const line = obj => JSON.stringify({ timestamp, ...obj }) + "\r\n";
const user = message => line({ type: "event_msg", payload: { type: "user_message", message } });
const answer = text => line({ type: "response_item", payload: {
  type: "message", role: "assistant", content: [{ type: "output_text", text }],
} });

function fixture(t, codex = true) {
  const root = fs.mkdtempSync(path.join(__dirname, "history-"));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const file = codex ? path.join(root, "sessions", "2026", "11", "28", "rollout-2026-11-28T12-15-15-" + uuid + ".jsonl")
    : path.join(root, "projects", "test", uuid + ".jsonl");
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const target = { id: (codex ? "codex:" : "") + uuid, agentId: codex ? "codex" : "claude-code", cwd: root };
  const header = line({ type: "session_meta", payload: { id: uuid, cwd: root } });
  fs.writeFileSync(file, codex ? header : "");
  return { root, file, target, header, ...createHistory({ codexHome: root, claudeConfigDir: root }) };
}

test("Codex mirrors, repeated prompts, event-only replies, partial UTF-8 and stable refresh", async t => {
  const { target, file, resolve, page } = fixture(t);
  assert.equal(await resolve(target), file);
  const part = Buffer.from(answer("完成"));
  fs.appendFileSync(file, user("same") + user("same") + answer("first") +
    line({ type: "event_msg", payload: { type: "agent_message", message: "first" } }) +
    line({ type: "event_msg", payload: { type: "agent_message", message: "next" } }) +
    line({ type: "response_item", payload: { type: "function_call", arguments: "SECRET" } }) +
    answer("x".repeat(90000)) + "broken\n");
  fs.appendFileSync(file, part.subarray(0, -9));
  const first = await page(target);
  assert.deepEqual(first.messages.map(m => m.text.slice(0, 5)), ["same", "same", "first", "next", "xxxxx"]);
  assert.equal(first.messages[4].truncated, true);
  fs.appendFileSync(file, part.subarray(-9));
  const second = await page(target);
  assert.deepEqual(second.messages.slice(0, -1), first.messages);
  assert.equal(second.messages.at(-1).text, "完成");
});

test("signed backward pages remain stable through appends and reject replacement files", async t => {
  const { target, file, page } = fixture(t);
  const texts = Array.from({ length: 100 }, (_, i) => String(i) + (i < 20 ? "字".repeat(3900) : ""));
  fs.appendFileSync(file, texts.map(user).join(""));
  let p = await page(target);
  const before = p.before;
  assert.match(before, /^[a-f0-9]{48}$/);
  fs.appendFileSync(file, user("new"));
  const all = [];
  do {
    assert.ok(Buffer.byteLength(JSON.stringify(p)) <= 40000);
    all.unshift(...p.messages.map(m => m.text));
    p = p.before ? await page(target, { before: p.before }) : null;
  } while (p);
  assert.deepEqual(all, texts);
  await assert.rejects(page(target, { before: "0".repeat(48) }));
  await assert.rejects(page({ ...target, sourcePid: 123 }, { before }));
  fs.renameSync(file, file + ".old");
  fs.copyFileSync(file + ".old", file);
  await assert.rejects(page(target, { before }));
});

test("backward cursor rejects a rewritten boundary with the same file identity and size", async t => {
  const { target, file, header, page } = fixture(t);
  const data = value => header + Array.from({ length: 100 }, (_, index) => user(value + String(index))).join("");
  fs.writeFileSync(file, data("A"));
  const original = fs.statSync(file, { bigint: true });
  const { before } = await page(target);
  assert.ok(before);
  fs.writeFileSync(file, data("B"));
  const changed = fs.statSync(file, { bigint: true });
  assert.equal(changed.ino, original.ino);
  assert.equal(changed.size, original.size);
  await assert.rejects(page(target, { before }), /history_unavailable/);
  assert.ok((await page(target)).messages.every(item => item.text.startsWith("B")));
});

test("refuses ambiguous discovery, escaped paths, mismatched metadata, remote and ephemeral targets", async t => {
  const { target, root, header, file, page } = fixture(t);
  const outside = path.join(root, path.basename(file));
  fs.writeFileSync(outside, header + user("SECRET"));
  for (const override of [{ transcriptPath: outside }, { cwd: path.dirname(root) }, { host: "remote" },
    { codexProfileId: "custom" }, { wslDistro: "wsl" }, { codexClientEphemeral: true }]) {
    await assert.rejects(page({ ...target, ...override }), /^Error: history_unavailable$/);
  }
  const alias = path.join(root, "sessions", "2025");
  fs.symlinkSync(root, alias, "junction");
  await assert.rejects(page({ ...target, transcriptPath: path.join(alias, path.basename(file)) }));
  fs.copyFileSync(file, path.join(root, "sessions", path.basename(file)));
  await assert.rejects(page(target));
  fs.writeFileSync(file, header.replace(uuid, "foreign") + user("SECRET"));
  await assert.rejects(page({ ...target, transcriptPath: file }));
});

test("Claude shows only the authorized main conversation and text blocks", async t => {
  const { target, file, page } = fixture(t, false);
  const row = { type: "user", sessionId: uuid, message: { role: "user", content: "hello" } };
  fs.writeFileSync(file, line(row) + line({ ...row, sessionId: "wrong" }) + line({ ...row, isMeta: true }) +
    line({ ...row, cwd: path.dirname(target.cwd) }) + line({ ...row, isSidechain: true }) + line({ ...row, toolUseResult: {} }) +
    line({ type: "assistant", sessionId: uuid, message: { role: "assistant",
      content: [{ type: "thinking", text: "SECRET" }, { type: "text", text: "world" }] } }));
  const result = await page(target);
  assert.deepEqual(result.messages.map(m => [m.role, m.text]), [["user", "hello"], ["assistant", "world"]]);
  assert.equal(result.messages[0].at, Date.parse(timestamp));
});

test("a delayed Codex response keeps its event ID and text obeys the transport contract", async t => {
  const { target, file, page } = fixture(t);
  const content = "🙂\u200b\r\nok";
  fs.appendFileSync(file, user("# AGENTS.md instructions for SECRET") +
    line({ type: "event_msg", payload: { type: "agent_message", message: content } }));
  const initial = await page(target);
  fs.appendFileSync(file, answer(content).replace("12:15:15", "12:16:16"));
  const updated = await page(target);
  assert.equal(updated.messages.length, 1);
  assert.equal(updated.messages[0].text, "🙂\nok");
  assert.equal(updated.messages[0].id, initial.messages[0].id);
  assert.notEqual(updated.messages[0].at, initial.messages[0].at);
});

test("Claude may flush the answer before the corresponding question", async t => {
  const { target, file, page } = fixture(t, false);
  fs.appendFileSync(file, line({ type: "assistant", sessionId: uuid, message: { role: "assistant", content: "reply" } }) +
    line({ type: "user", timestamp: "2026-11-28T12:15:14.990Z", sessionId: uuid, message: { role: "user", content: "prompt" } }));
  assert.deepEqual((await page(target)).messages.map(m => m.text), ["prompt", "reply"]);
});

test("opted-in Codex activity is capped and omits tool details and results", async t => {
  const { target, file, page } = fixture(t);
  const item = payload => line({ type: "response_item", payload });
  const names = [...Array(12).fill("read_file"), "exec_command", "internal_SECRET_tool"];
  fs.appendFileSync(file, user("hello") +
    names.map(name => item({ type: "function_call", name, arguments: "SECRET", call_id: "SECRET" })).join("") +
    item({ type: "function_call", name: "request_user_input" }) +
    item({ type: "function_call_output", output: "SECRET" }) + answer("world"));
  const legacy = await page(target);
  const { activity, ...messages } = await page(target, { includeActivity: true });
  assert.deepEqual(messages, legacy);
  assert.equal(activity.length, 12);
  assert.deepEqual(activity.slice(-2).map(event => event.kind), ["command", "other"]);
  assert.equal(new Set(activity.map(event => event.id)).size, 12);
  assert.ok(activity.every(event => /^[0-9a-f]{32}$/.test(event.id) && event.at === Date.parse(timestamp)));
  assert.ok(!JSON.stringify(activity).includes("SECRET"));
  assert.deepEqual((await page(target, { includeActivity: true })).activity, activity);
});

test("Claude activity comes only from authorized main assistant blocks", async t => {
  const { target, file, page } = fixture(t, false);
  const row = { type: "assistant", sessionId: uuid, cwd: target.cwd, message: { role: "assistant",
    content: [{ type: "tool_use", name: "Read", input: { file_path: "SECRET" } },
      { type: "tool_use", name: "AskUserQuestion" }, { type: "tool_result", content: "SECRET" }] } };
  fs.appendFileSync(file, line(row) + line({ ...row, isSidechain: true }) +
    line({ ...row, sessionId: "foreign" }) + line({ ...row, cwd: path.dirname(target.cwd) }) +
    line({ sessionId: uuid }));
  const result = await page(target, { includeActivity: true });
  assert.deepEqual(result.messages, []);
  assert.deepEqual(result.activity.map(event => event.kind), ["read"]);
  assert.ok(!JSON.stringify(result).includes("SECRET"));
});
