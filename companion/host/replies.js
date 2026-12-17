"use strict";

const { summaries } = require("./mobile");
const { isDeepStrictEqual } = require("node:util");

function excerpt(raw) {
  if (typeof raw !== "string") return null;
  const source = raw.replace(/\r\n?/g, "\n");
  const text = source.slice(0, 2048).replace(/[\uD800-\uDBFF]$/, "");
  if (!text.trim() || !text.isWellFormed() || /[\p{Cc}\p{Cf}]/u.test(text.replace(/[\n\t]/g, ""))) return null;
  return { text, truncated: source.length > text.length };
}

function candidates(snapshot) {
  const choices = [];
  for (const entry of snapshot?.sessions || []) {
    const content = excerpt(entry?.assistantLastOutput);
    if (!content) continue;
    const row = summaries({ sessions: [entry] })[0];
    if (!row || /[\p{Cc}\p{Cf}]/u.test(row.project)) continue;
    choices.push({ entry, row, content });
    if (choices.length === 64) break;
  }
  return choices;
}

function choices(snapshot) {
  return candidates(snapshot).map(({ row: { id, project, title } }) => ({ id, project, title }));
}

// Content is materialized only for the exact phone/session selected by the desktop user.
function proposal(device, snapshot, sessionId) {
  if (!device?.allowed || !device.online) return null;
  const matches = candidates(snapshot).filter(item => item.row.id === sessionId);
  if (matches.length !== 1) return null;
  const [{ entry, row, content }] = matches;
  const { text, truncated } = content;
  return {
    deviceId: device.id, code: device.code, name: device.name,
    generation: [entry.platform, entry.provider, entry.sourcePid],
    label: row.project + " · " + row.title,
    reply: { sessionId, text, updatedAtMillis: row.updatedAtMillis,
      truncated: truncated || entry.assistantLastOutputTruncated === true },
  };
}

async function review({ select, confirm, send }) {
  const before = select();
  if (!before) throw Error("Reply unavailable");
  const until = Date.now() + 90000;
  if (!await confirm(before)) return;
  if (Date.now() > until || !isDeepStrictEqual(before, select())) throw Error("Reply changed");
  send({ op: "shareReply", id: before.deviceId, reply: before.reply });
}

// Use an OS modal owned by the trusted settings window. The renderer never receives the text.
function ask(win, item) {
  const { dialog, app } = require("electron");
  const zh = app.getLocale().startsWith("zh");
  return dialog.showMessageBox(win, {
    type: "warning", title: zh ? "仅分享本条回复 · 5 分钟" : "Share only this reply for 5 minutes",
    buttons: zh ? ["取消", "确认分享本条"] : ["Cancel", "Share this reply"], defaultId: 0, cancelId: 0,
    message: item.name + " · " + item.code + "\n" + item.label,
    detail: (zh ? "请核对手机编号和内容，回复可能包含隐私。不会同步后续回复。" :
      "Check the phone code and content for private information. Future replies are excluded.") +
      (item.reply.truncated ? (zh ? "（已截断）" : " (truncated)") : "") + "\n\n" + item.reply.text,
  }).then(result => result.response === 1);
}

module.exports = { choices, proposal, review, ask };
