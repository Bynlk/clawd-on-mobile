"use strict";

const fs = require("node:fs");
const path = require("node:path");
const readline = require("node:readline");
const { createLan } = require("../plugins/android/lan");

async function main() {
  const dir = fs.mkdtempSync(path.join(__dirname, "../android/app/build/lan-peer-"));
  const card = { id: "a".repeat(32), sessionId: "b".repeat(64), question: "Choose one",
    options: [{ label: "A" }, { label: "B", description: "Second option" }] };
  const approval = { id: "c".repeat(32), sessionId: card.sessionId, tool: "Read", path: "src/example.txt" };
  const commandApproval = { id: "e".repeat(32), sessionId: card.sessionId, tool: "CodexCommand",
    command: "Write-Output 'isolated test'" };
  const multiple = { id: "d".repeat(32), sessionId: card.sessionId, multiple: true, question: "Choose several",
    options: [{ label: "First" }, { label: "Second" }, { label: "Third" }] };
  let answered = false;
  let reviewed = false;
  let commandReviewed = false;
  let multipleAvailable = false;
  let customAvailable = false;
  let formAvailable = false;
  const peer = createLan({ dir, allowLoopback: true, requestNoticeState: () => ({ ok: true,
    items: [{ id: "one", activity: "attention" }] }),
    requestDecisionNotice: () => ({ ok: true, pending: "b".repeat(32), title: "Never expose this" }),
    requestQuestion(command) {
      if (command.op === "questions") return { ok: true, items: answered ? [] : [card] };
      if (command.op === "questionForms" && formAvailable) return { ok: true, items: [
        { id: "f".repeat(32), sessionId: card.sessionId, prompts: [
          { question: card.question, options: card.options, multiple: false },
          { question: multiple.question, options: multiple.options, multiple: true, freeText: true },
        ] },
      ] };
      if (command.op === "questionsV2" || command.op === "questionForms") return { ok: true, items: [
        ...(answered ? [] : [{ ...card, multiple: false, ...(customAvailable ? { freeText: true } : {}) }]),
        ...(multipleAvailable ? [multiple] : []),
      ] };
      if (command.op === "answerQuestionForm") {
        if (!formAvailable || command.requestId !== "f".repeat(32) ||
          JSON.stringify(command.answers) !== JSON.stringify([{ mask: 2 }, { mask: 5, text: "追加" }])) {
          return { ok: false, error: "denied" };
        }
        formAvailable = false;
        return { ok: true, status: "accepted" };
      }
      if (command.op === "answerQuestionText") {
        if (!customAvailable || command.requestId !== card.id || command.choice !== 0 || command.text !== "自定义回答") {
          return { ok: false, error: "denied" };
        }
        answered = true;
        return { ok: true, status: "accepted" };
      }
      if (command.op === "answerMultiQuestion") {
        if (!multipleAvailable || command.requestId !== multiple.id || command.choice !== 5) return { ok: false, error: "denied" };
        multipleAvailable = false;
        return { ok: true, status: "accepted" };
      }
      if (command.op === "readApprovals") return { ok: true, items: reviewed ? [] : [approval] };
      if (command.op === "commandApprovals") return { ok: true, items: commandReviewed ? [] : [commandApproval] };
      if (command.op === "answerCommandApproval") {
        if (commandReviewed || command.requestId !== commandApproval.id || command.choice !== 1) return { ok: false, error: "denied" };
        commandReviewed = true;
        return { ok: true, status: "accepted" };
      }
      if (command.op === "answerReadApproval") {
        if (reviewed || command.requestId !== approval.id || command.choice !== 1) return { ok: false, error: "denied" };
        reviewed = true;
        return { ok: true, status: "accepted" };
      }
      if (answered || command.requestId !== card.id || command.choice !== 1) return { ok: false, error: "denied" };
      answered = true;
      return { ok: true, status: "accepted" };
    },
  });
  try {
    const { port } = await peer.start("127.0.0.1");
    for await (const command of readline.createInterface({ input: process.stdin })) {
      switch (command) {
        case "invite":
          console.log((await peer.invite()).invite.qr);
          continue;
        case "grant":
          peer.setSessions([{ id: "one", agent: "Codex", project: "Project", title: "测试", updatedAtMillis: 42 }]);
          peer.grant(peer.snapshot().devices[0].id, true);
          break;
        case "deny": peer.grant(peer.snapshot().devices[0].id, false); break;
        case "activity": peer.activity(peer.snapshot().devices[0].id, true); break;
        case "disableActivity": peer.activity(peer.snapshot().devices[0].id, false); break;
        case "multiple": multipleAvailable = true; break;
        case "custom": customAvailable = true; break;
        case "form": formAvailable = true; break;
        case "share":
          peer.shareReply(peer.snapshot().devices[0].id, {
            sessionId: "one", text: "Reply\n\t测试", truncated: true, updatedAtMillis: 42
          });
          break;
        case "clear": peer.clearReply(peer.snapshot().devices[0].id); break;
        case "revoke": peer.revoke(peer.snapshot().devices[0].id); break;
        case "stop": await peer.stop(); break;
        case "restart": await peer.start("127.0.0.1", port); break;
        default: throw Error("Unknown test command");
      }
      console.log("ok");
    }
  } finally {
    await peer.stop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

main().catch(error => { console.error(error); process.exitCode = 1; });
