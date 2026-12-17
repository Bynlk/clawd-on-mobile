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
  if (op === "stop" || op === "invite" || op === "retrySave") return { op };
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

function marked(s) {
  return s.pendingAttention || s.state === "notification" || s.effectiveState === "notification";
}

// Match the upstream Map key first. Raw thread IDs can recur across agents and
// environments, so consult the whole snapshot (including hidden sessions).
function attention(snapshot, entries) {
  const sessions = (snapshot?.sessions || []).filter(s => s?.id);
  const active = new Set(sessions.filter(marked).map(s => s.id));
  const ambiguous = new Set();
  for (const p of entries) {
    // Passive status cues are not questions. Native question cards still count.
    if (!p || p.res?.destroyed || p.res?.writableEnded ||
        p.isCodexNotify || p.isKimiNotify || p.isKiroDesktopNotify) continue;
    const scoped = sessions.filter(s =>
      (!p.agentId || p.agentId === s.agentId) &&
      (!p.profileId || p.profileId === (s.profileId || "local")) &&
      (!p.host || p.host === s.host) && (!p.wslDistro || p.wslDistro === s.wslDistro) &&
      (!p.platform || p.platform === s.platform) &&
      (p.codexProfileId || "default") === (s.codexProfileId || "default"));
    const exact = scoped.find(s => s.id === p.sessionId);
    if (exact) {
      active.add(exact.id);
      continue;
    }
    const raw = p.rawSessionId || p.sessionId;
    if (typeof raw !== "string" || !raw) continue;
    const matches = scoped.filter(s => {
      if ((!p.host && !p.profileId && s.host) ||
          (!p.wslDistro && !p.platform && (s.wslDistro || s.platform === "wsl")) ||
          (!p.profileId && !p.host && s.profileId && s.profileId !== "local")) return false;
      const id = s.rawSessionId || s.id;
      return id === raw || (s.agentId === "codex" && id.replace(/^codex:/, "") === raw.replace(/^codex:/, ""));
    });
    // Never display a guessed match. Withhold sending if the target could be pending.
    for (const s of matches) (matches.length === 1 ? active : ambiguous).add(s.id);
  }
  return { active, ambiguous };
}

// A recent event may precede registration or outlive a bubble. It is not proof
// of a live request, but input must wait for a subsequent safe event.
function recentNotice(s) {
  return ["PermissionRequest", "CodexUserInputRequest", "Elicitation", "Notification"].includes(s.lastEvent?.rawEvent);
}

function activityOf(s) {
  if (s.badge === "interrupted" || s.badge === "done") return s.badge;
  if (recentNotice(s)) return "attention";
  if (s.badge === "running" || s.badge === "idle") return s.badge;
  return null;
}

function summaries(snapshot, includeActivity = false, entries) {
  const rows = [];
  const live = includeActivity && attention(snapshot, entries ?? []).active;
  for (const s of snapshot?.sessions || []) {
    if (!s || typeof s.id !== "string" || !s.id || s.hiddenFromHud || s.headless || s.state === "sleeping") continue;
    const agent = typeof s.agentId === "string" && /^[\w.-]{1,64}$/.test(s.agentId) ? s.agentId : "Agent";
    const project = typeof s.cwd === "string" ? s.cwd.split(/[\\/]/).filter(Boolean).pop() : null;
    const id = createHash("sha256").update(JSON.stringify([s.host, agent, s.id, s.cwd, s.platform, s.provider, s.sourcePid])).digest("hex");
    // Upstream titles may contain the first user prompt. Use a stable pseudonym instead.
    const activity = includeActivity && (live.has(s.id) ? "attention" : activityOf(s));
    rows.push({ id, agent, ...(activity ? { activity } : {}), project: project?.slice(0, 64) || "—",
      title: agent + " · " + id.slice(0, 8),
      updatedAtMillis: Number.isSafeInteger(s.updatedAt) && s.updatedAt >= 0 ? s.updatedAt : 0 });
    if (rows.length === 64) break;
  }
  return rows;
}

module.exports = { interfaces, control, summaries, attention, recentNotice, marked };
