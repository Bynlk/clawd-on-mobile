"use strict";

const fs = require("node:fs");
const path = require("node:path");

// These helpers live in the pinned upstream tree. Never run a command supplied by a phone.
function createDelivery({ upstream = path.join(__dirname, "../.."), queueOptions } = {}) {
  const { deriveCodexHomeFromTranscriptPath, getCodexThreadId } = require(path.join(upstream, "codex-thread-id"));
  const { createCodexQueueDeliveryAdapter } = require(path.join(upstream, "codex-queue-delivery"));
  const { createWindowsConsoleInputDeliveryAdapter } = require(path.join(upstream, "windows-console-input"));
  const queue = createCodexQueueDeliveryAdapter({ timeoutMs: 4500, ...queueOptions });
  const { createClaude } = require("./claude");
  const adapter = createWindowsConsoleInputDeliveryAdapter();
  const claude = createClaude({ adapter });
  function codexEntry(target) {
    const codexHome = deriveCodexHomeFromTranscriptPath(target.transcriptPath, process.platform);
    const entry = { ...target, codexHome };
    const thread = getCodexThreadId(entry);
    if (!codexHome || !queue.canDeliver(entry) || !thread || !/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(thread)
        || !path.basename(target.transcriptPath).toLowerCase().includes(thread.toLowerCase())) return null;
    return entry;
  }
  async function bind(target, others) {
    if (target.agentId === "claude-code") return claude.bind(target, others);
    const entry = codexEntry(target);
    if (!entry || !fs.existsSync(entry.transcriptPath)) return null;
    return { thread: getCodexThreadId(entry), home: entry.codexHome };
  }
  async function send(target, others, proof, text, validate, getPeers) {
    if (target.agentId === "claude-code") return createClaude({ adapter, getPeers }).deliver({ target, others, proof, text, validate });
    const entry = codexEntry(target);
    if (!entry || getCodexThreadId(entry) !== proof.thread || entry.codexHome !== proof.home) return "failed";
    const result = await queue.deliver({ entry, promptText: text,
      validateBeforeInput: async () => ({ ok: await validate(), errorClass: "target_changed" }) });
    if (result.status === "queued" && result.delivered) return "queued";
    return ["target_changed", "codex_queue_unavailable", "codex_queue_unsupported",
      "codex_thread_id_invalid", "empty_prompt"].includes(result.errorClass) ? "failed" : "unknown";
  }
  return { bind, send };
}

module.exports = { createDelivery };
