"use strict";

const os = require("node:os");
const { createHash } = require("node:crypto");

function interfaces() {
  return [...new Set(Object.values(os.networkInterfaces()).flat().filter(n =>
    n && !n.internal && n.family === "IPv4" && /^(10\.|172\.(1[6-9]|2\d|3[01])\.|192\.168\.)/.test(n.address)
  ).map(n => n.address))];
}

// Never forward renderer-supplied payloads. Only the host can inject session data.
function control(input) {
  const { op, host, id, allowed } = input || {};
  if (op === "start" && interfaces().includes(host)) return { op, host };
  if (op === "stop" || op === "invite") return { op };
  if (typeof id === "string" && /^[a-f0-9]{32}$/.test(id)) {
    if (op === "revoke" || op === "clearReply") return { op, id };
    if (op === "chat" && [null, "read", "write"].includes(input.mode) &&
        typeof input.sessionId === "string" && /^[a-f0-9]{64}$/.test(input.sessionId)) {
      return { op, id, sessionId: input.sessionId, mode: input.mode };
    }
    if (op === "reviewReply" && typeof input.sessionId === "string" && /^[a-f0-9]{64}$/.test(input.sessionId)) {
      return { op, id, sessionId: input.sessionId };
    }
    if ((op === "grant" || op === "activity") && typeof allowed === "boolean") return { op, id, allowed };
  }
  throw new Error("Invalid Android action");
}

// A snapshot describes the latest event. It carries no live approval capability.
function activityOf(s) {
  if (s.badge === "interrupted" || s.badge === "done") return s.badge;
  if (["PermissionRequest", "Elicitation", "Notification"].includes(s.lastEvent?.rawEvent)) return "attention";
  if (s.badge === "running" || s.badge === "idle") return s.badge;
  return null;
}

function summaries(snapshot, includeActivity = false) {
  const rows = [];
  for (const s of snapshot?.sessions || []) {
    if (!s || typeof s.id !== "string" || !s.id || s.hiddenFromHud || s.headless || s.state === "sleeping") continue;
    const agent = typeof s.agentId === "string" && /^[\w.-]{1,64}$/.test(s.agentId) ? s.agentId : "Agent";
    const project = typeof s.cwd === "string" ? s.cwd.split(/[\\/]/).filter(Boolean).pop() : null;
    const id = createHash("sha256").update(JSON.stringify([s.host, agent, s.id, s.cwd, s.platform, s.provider, s.sourcePid])).digest("hex");
    // Upstream titles may contain the first user prompt. Use a stable pseudonym instead.
    const activity = includeActivity && activityOf(s);
    rows.push({ id, agent, ...(activity ? { activity } : {}), project: project?.slice(0, 64) || "—",
      title: agent + " · " + id.slice(0, 8),
      updatedAtMillis: Number.isSafeInteger(s.updatedAt) && s.updatedAt >= 0 ? s.updatedAt : 0 });
    if (rows.length === 64) break;
  }
  return rows;
}

module.exports = { interfaces, control, summaries };
