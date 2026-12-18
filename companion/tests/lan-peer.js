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
  let answered = false;
  let reviewed = false;
  const peer = createLan({ dir, allowLoopback: true, requestNoticeState: () => ({ ok: true,
    items: [{ id: "one", activity: "attention" }] }),
    requestQuestion(command) {
      if (command.op === "questions") return { ok: true, items: answered ? [] : [card] };
      if (command.op === "readApprovals") return { ok: true, items: reviewed ? [] : [approval] };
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
