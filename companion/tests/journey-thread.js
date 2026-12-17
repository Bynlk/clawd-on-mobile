"use strict";

const fs = require("node:fs");
const path = require("node:path");
const assert = require("node:assert/strict");

module.exports = function journeyThread(profile, src, badge) {
  const uuid = require("node:crypto").randomUUID();
  const id = "codex:" + uuid;
  const cwd = path.join(profile, "Workspace");
  const home = path.join(profile, ".codex");
  const transcriptPath = path.join(home, "sessions", "2026", "12", "17", "rollout-2026-12-17T00-00-00-" + uuid + ".jsonl");
  fs.mkdirSync(path.dirname(transcriptPath), { recursive: true });
  fs.mkdirSync(cwd);
  function record(type, payload) {
    fs.appendFileSync(transcriptPath, JSON.stringify({ timestamp: new Date().toISOString(), type, payload }) + "\n");
  }
  record("session_meta", { id: uuid, cwd, cli_version: "0.178.0", originator: "codex-tui", timestamp: new Date().toISOString(), source: "cli" });
  const append = text => record("response_item", { type: "message", role: "assistant", content: [{ type: "output_text", text }] });
  for (let i = 0; i < 55; ++i) append("Reply " + i);
  const entry = () => ({ agentId: "codex", state: badge() === "running" ? "working" : "idle",
    requiresCompletionAck: badge() === "done", cwd, rawSessionId: id, codexOriginator: "codex-tui",
    transcriptPath, sessionTitle: "must not leak", assistantLastOutput: "Isolated reply", updatedAt: 42 });
  let dispatched = 0;
  const queueOptions = {
    executableCandidates: [process.env.CLAWD_TEST_CODEX],
    execFile(command, args, options, callback) {
      const [key, live] = current();
      if (key !== id) {
        assert.equal(options.env.CODEX_HOME, live.codexHome);
        assert.deepEqual(args, ["queue", "--thread=" + live.rawSessionId, "--message=isolated mobile followup"]);
        return require("node:child_process").execFile(command, args, { ...options, cwd: live.cwd }, callback);
      }
      assert.equal(options.env.CODEX_HOME, home);
      assert.deepEqual(args, ["queue", "--thread=" + uuid, "--message=isolated"]);
      dispatched++;
      return require("node:child_process").execFile(command, args, { ...options, cwd }, callback);
    },
  };
  let current = () => [id, entry()];
  function switchToLive() {
    if (process.env.CLAWD_TEST_THREAD) {
      const t = JSON.parse(process.env.CLAWD_TEST_THREAD);
      const root = path.dirname(t.codexHome);
      assert.equal(path.dirname(root), path.resolve(__dirname, "../.work"));
      assert.match(path.basename(root), /^codex-live-[A-Za-z0-9]+$/);
      assert.equal(t.codexHome, path.join(root, "home"));
      current = () => [t.id, { ...t, state: "idle", requiresCompletionAck: true, updatedAt: 43,
        codexProfileId: "isolated" }];
      return;
    }
    const target = JSON.parse(process.env.CLAWD_TEST_CLAUDE);
    assert.equal(path.dirname(target.cwd), path.resolve(__dirname, "../.work"));
    assert.match(path.basename(target.cwd), /^claude-smoke-[A-Za-z0-9]+$/);
    current = () => [target.id, { ...target, requiresCompletionAck: true, updatedAt: 43 }];
  }
  const delivery = require(path.join(src, "companion/host/delivery")).createDelivery({ queueOptions });
  const approvals = [];
  return {
    append, switchToLive,
    check: () => assert.equal(dispatched, 2),
    setPending(active) {
      approvals.length = 0;
      if (active) approvals.push({ sessionId: id, rawSessionId: id, agentId: "codex", isCodex: true, profileId: "local" });
    },
    options: {
      readSessions: () => require(path.join(src, "state-session-snapshot")).buildSessionSnapshot(new Map([current()])),
      readRuntime: key => key === current()[0] ? current()[1] : undefined,
      pending: () => approvals,
      chatOptions: { confirm: async () => true, delivery },
    },
  };
};
