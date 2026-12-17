"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { choices, proposal, review } = require("../host/replies");
const { control } = require("../host/mobile");

function fixture() {
  const device = { allowed: true, online: true, code: "0123456789ab", name: "Phone", id: "b".repeat(32) };
  const entry = { agentId: "codex", id: "private-id", cwd: "D:/private/lib", sourcePid: 101,
    assistantLastOutput: "private reply", updatedAt: 1234, sessionTitle: "private prompt" };
  const snapshot = { sessions: [entry] };
  const [choice] = choices(snapshot);
  const select = () => proposal(device, snapshot, choice.id);
  return { device, entry, choice, select, snapshot };
}

test("settings cannot inject a reply or obtain raw output via choices", () => {
  const { device, choice } = fixture();
  assert.doesNotMatch(JSON.stringify(choice), /private/);
  const cmd = { op: "reviewReply", id: device.id, sessionId: choice.id };
  assert.deepEqual(control({ ...cmd, reply: "forged" }), cmd);
  assert.throws(() => control({ ...cmd, op: "shareReply" }));
  assert.throws(() => control({ ...cmd, sessionId: "arbitrary" }));
});

test("cancel, revoke, disappearing target, changed process or changed answer never transfer text", async () => {
  for (const change of [
    f => { f.device.allowed = false; },
    f => { f.device.online = false; },
    f => { f.entry.sourcePid++; },
    f => { f.entry.assistantLastOutput += "more"; },
    f => { f.snapshot.sessions = []; },
    f => { f.snapshot.sessions.push({ ...f.entry }); },
  ]) {
    const f = fixture();
    const sent = [];
    await assert.rejects(review({ select: f.select, confirm: async () => { change(f); return true; },
      send: msg => sent.push(msg) }), /changed/);
    assert.deepEqual(sent, []);
  }
  await review({ select: fixture().select, confirm: async () => false, send: () => assert.fail("cancelled") });
});

test("approved transfer contains only the reviewed block and exact device", async () => {
  const { select, entry, device, choice } = fixture();
  entry.assistantLastOutput = "x".repeat(2047) + "🙂end";
  const sent = [];
  await review({ select, confirm: async () => true, send: msg => sent.push(msg) });
  assert.deepEqual(sent, [{ op: "shareReply", id: device.id, reply: {
    sessionId: choice.id, text: "x".repeat(2047), truncated: true, updatedAtMillis: 1234,
  } }]);
  entry.assistantLastOutput = "one\r\ntwo";
  assert.equal(select().reply.text, "one\ntwo");
  entry.assistantLastOutput = "skip\u202e";
  assert.equal(select(), null);
  assert.deepEqual(choices({ sessions: [entry] }), []);
});

test("a new process or environment cannot inherit the previous session projection", () => {
  const { entry, choice } = fixture();
  for (const change of [{ sourcePid: 202 }, { platform: "wsl" }, { provider: "different" }]) {
    const [next] = choices({ sessions: [{ ...entry, ...change }] });
    assert.notEqual(next.id, choice.id);
  }
});
