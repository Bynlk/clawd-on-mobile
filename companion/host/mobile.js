"use strict";

const os = require("node:os");
const { createHash } = require("node:crypto");

function interfaces() {
  return [...new Set(Object.values(os.networkInterfaces()).flat().filter(n =>
    n && !n.internal && n.family === "IPv4" && /^(10\.|172\.(1[6-9]|2\d|3[01])\.|192\.168\.)/.test(n.address)
  ).map(n => n.address))];
}

// Never forward renderer-supplied payloads. Only the host can inject session data.
function managedChoice(value) {
  return (Number.isInteger(value) && value >= 0 && value < 8) ||
    (typeof value === "string" && value.length <= 400 && value.length > 0 && value === value.trim() &&
      value.isWellFormed() && !/[\p{Cc}\p{Cf}]/u.test(value));
}

function control(input) {
  const { op, host, id, allowed } = input || {};
  if (op === "start" && interfaces().includes(host)) return { op, host };
  if (["stop", "invite", "retrySave", "relayStart", "relayStop"].includes(op)) return { op };
  if (["managedCodexStart", "managedCodexStop"].includes(op)) return { op };
  if (op === "managedCodexPrompt" && typeof input.prompt === "string" && input.prompt.length <= 4000 &&
      input.prompt.trim() && !/[\p{Cc}\p{Cf}]/u.test(input.prompt)) return { op, prompt: input.prompt.trim() };
  if (op === "managedCodexAnswer" && typeof input.requestId === "string" && /^[a-f0-9]{32}$/.test(input.requestId) &&
      managedChoice(input.choice)) {
    return { op, requestId: input.requestId, choice: input.choice };
  }
  if (op === "managedCodexFormAnswer" && typeof input.requestId === "string" && /^[a-f0-9]{32}$/.test(input.requestId) &&
      Array.isArray(input.choices) && input.choices.length >= 2 && input.choices.length <= 4 &&
      input.choices.every(managedChoice)) {
    return { op, requestId: input.requestId, choices: [...input.choices] };
  }
  if (["questionsEnabled", "approvalsEnabled"].includes(op) && typeof allowed === "boolean") return { op, allowed };
  if (typeof id === "string" && /^[a-f0-9]{32}$/.test(id)) {
    if (["shareQuestion", "shareApproval", "shareManagedCommand", "shareRelayQuestion", "shareRelayCommand"].includes(op) &&
        typeof input.requestId === "string" && /^[a-f0-9]{32}$/.test(input.requestId)) {
      return { op, id, requestId: input.requestId };
    }
    if (["revoke", "clearReply", "shareRelayProfile", "cancelRelayProfile"].includes(op)) return { op, id };
    if (op === "chat" && [null, "read", "write"].includes(input.mode) &&
        typeof input.sessionId === "string" && /^[a-f0-9]{64}$/.test(input.sessionId)) {
      return { op, id, sessionId: input.sessionId, mode: input.mode };
    }
    if (op === "relayHistory" && typeof allowed === "boolean" &&
        (input.mode === undefined || (allowed && ["read", "write"].includes(input.mode))) &&
        typeof input.sessionId === "string" && /^[a-f0-9]{64}$/.test(input.sessionId)) {
      return { op, id, sessionId: input.sessionId, allowed, ...(input.mode === "write" ? { mode: "write" } : {}) };
    }
    if (["reviewReply", "projectFile"].includes(op) && typeof input.sessionId === "string" && /^[a-f0-9]{64}$/.test(input.sessionId)) {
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

// bb0f7767 state-priority.js: choose the logical state before resolving its
// display hint. Equal priorities retain the first state, but the latest row
// of that state owns the hint (state-visual-resolver.js).
const priorities = new Map(Object.entries({
  error: 8, notification: 7, sweeping: 6, attention: 5, carrying: 4, juggling: 4,
  executing: 3.5, working: 3, thinking: 2, idle: 1,
}));
const hints = new Map([
  ["clawd-working-thinking.svg", "thinking"],
  ["clawd-working-juggling.svg", "juggling"],
  ["clawd-working-conducting.svg", "juggling"],
  ["clawd-headphones-groove.svg", "juggling"],
  ["clawd-working-building.svg", "working"],
  ["clawd-working-typing.svg", "working"],
  ["clawd-working-debugger.svg", "working"],
  ["claude-design", "working"],
]);
// state.js stores one-shots as idle with the original event in recentEvents.
// Bound these cues to Clawd's minimum display times, never a stale badge.
const cueMs = new Map(Object.entries({
  attention: 4000, error: 5000, sweeping: 5500, notification: 5000, carrying: 3000,
}));

function petState(snapshot, entries = [], readRuntime, now = Date.now()) {
  if (!Array.isArray(snapshot?.sessions)) return "idle";
  const { active } = attention(snapshot, entries.filter(p =>
    !p?._delayedResolve && !p?.res?.closed && !p?.res?.writableFinished));
  let best = "idle", hint, latest = -1;
  for (const s of snapshot.sessions) {
    if (!s || typeof s.id !== "string" || !s.id || s.headless || s.hiddenFromHud ||
        s.hudHiddenByPreference || s.state === "sleeping") continue;
    const raw = readRuntime?.(s.id);
    if (raw?.headless || raw?.state === "sleeping") continue;
    const runtime = raw && (!raw.agentId || raw.agentId === s.agentId) &&
      (!raw.profileId || raw.profileId === (s.profileId || "local")) &&
      (!raw.codexProfileId || raw.codexProfileId === (s.codexProfileId || "default")) &&
      (!raw.rawSessionId || raw.rawSessionId === s.rawSessionId) &&
      (!raw.state || raw.state === s.state) ? raw : null;
    let state = active.has(s.id) ? "notification" : s.effectiveState ?? s.state;
    if (state === "idle") {
      const event = Array.isArray(runtime?.recentEvents) ? runtime.recentEvents.at(-1) : null;
      const age = now - event?.at;
      if (Number.isSafeInteger(event?.at) && age >= 0 && age < cueMs.get(event.state)) state = event.state;
    }
    const at = Number.isFinite(s.updatedAt) ? s.updatedAt : 0;
    if (priorities.get(state) > priorities.get(best) || (state === best && at >= latest)) {
      best = state;
      latest = at;
      hint = runtime?.displayHint ?? s.displayHint;
    }
  }
  if (["working", "executing", "thinking", "juggling"].includes(best)) {
    return hints.get(hint) || (best === "executing" ? "working" : best);
  }
  return best;
}

module.exports = { interfaces, control, summaries, attention, recentNotice, marked, petState };
