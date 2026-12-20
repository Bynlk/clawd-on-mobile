"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { createHash, randomBytes } = require("node:crypto");
const { summaries, attention, recentNotice, marked } = require("./mobile");
const { createHistory } = require("./history");

const digest = fields => createHash("sha256").update(JSON.stringify(fields)).digest("hex");
const unavailable = { ok: false, error: "unavailable" };
const denied = { ok: false, error: "denied" };
const uuid = /^(?:codex:)?[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i;
const key = (device, session, relay) => (relay ? "relay:" : "") + device + ":" + session;

// A receipt contains neither prompt nor reply. Claim the operation before crossing the CLI boundary.
// A crash after claiming remains unknown, never a signal to dispatch again.
function receipts(profile) {
  function filename(r) {
    return path.join(profile, "operations", digest([r.deviceId, r.sessionId, r.operationId]));
  }
  function result(r) {
    try {
      const status = fs.readFileSync(filename(r), "utf8");
      if (["queued", "failed"].includes(status)) return status;
    } catch { /* Missing or incomplete receipt. */ }
    return "unknown";
  }
  function claim(r) {
    const file = filename(r);
    fs.mkdirSync(path.dirname(file), { recursive: true, mode: 0o700 });
    try {
      fs.writeFileSync(file, "unknown", { mode: 0o600, flag: "wx", flush: true });
    } catch (error) {
      if (error.code === "EEXIST") return null;
      throw error;
    }
    return status => fs.writeFileSync(file, status, { flush: true });
  }
  return { result, claim };
}

function candidates(snapshot) {
  const result = [];
  for (const s of snapshot?.sessions || []) {
    if (!["codex", "claude-code"].includes(s.agentId) || s.host || s.wslDistro ||
        s.codexClientEphemeral || ["webui", "wsl"].includes(s.platform) ||
        !uuid.test(s.rawSessionId || s.id)) continue;
    const row = summaries({ sessions: [s] })[0];
    if (row) result.push({ s, row });
    if (result.length === 64) break;
  }
  return result;
}

function identity(t) {
  return digest([t.id, t.rawSessionId, t.agentId, t.agentPid, t.sourcePid, t.cwd, t.platform,
    t.codexOriginator, t.codexProfileId, t.claudeConfigDir, t.transcriptPath, t.provider]);
}

function fileKey(filename) {
  const stat = fs.statSync(filename, { bigint: true });
  return [stat.dev, stat.ino, stat.birthtimeNs].join(":");
}

function createChat({ profile, readSessions, readRuntime, pending, getLan, dispatch,
  history = createHistory(), delivery, confirm }) {
  const grants = new Map();
  const busy = new Set();
  const ledger = receipts(profile);
  let confirming = null;
  function device(id, relay) {
    const lan = getLan();
    return lan?.running && lan.devices.find(d => d.id === id && d.allowed &&
      (relay ? lan.relayReads && d.relayOnline : d.online));
  }
  function target(sessionId, snapshot = readSessions()) {
    const list = candidates(snapshot).filter(x => x.row.id === sessionId);
    if (list.length !== 1) return null;
    const { s, row } = list[0];
    const raw = readRuntime(s.id);
    if (!raw || raw.agentId !== s.agentId || raw.cwd !== s.cwd || raw.host || raw.wslDistro ||
        raw.headless || raw.codexClientEphemeral || raw.state === "sleeping") return null;
    const t = { ...s, ...raw, id: s.id, rawSessionId: s.rawSessionId || s.id, badge: s.badge };
    if (raw.rawSessionId && raw.rawSessionId !== t.rawSessionId) return null;
    return { t, row };
  }
  function listed(snapshot) {
    for (const grant of grants.values()) if (grant.active) access(grant);
    return candidates(snapshot).map(({ row: { id, project, title } }) => ({ id, project, title }));
  }
  function invalidate(id, sessionId, relay) {
    const matches = grant => (id === undefined || grant.deviceId === id) &&
      (sessionId === undefined || grant.sessionId === sessionId) && (relay === undefined || grant.relay === relay);
    if (confirming && matches(confirming)) confirming.cancelled = true;
    for (const [k, grant] of grants) if (matches(grant)) grants.delete(k);
  }
  function revoke(id, sessionId, relay) {
    invalidate(id, sessionId, relay);
    dispatch(relay ? { op: "relayHistory", id, sessionId, allowed: false } : { op: "chat", id, sessionId, mode: null });
  }
  function published(device, grant) {
    return grant.relay ? device?.relayLease === grant.lease &&
      (grant.mode === "write" ? device?.relayWrites : device?.relayReads)?.includes(grant.sessionId)
      : device?.chats?.[grant.sessionId] === grant.mode;
  }
  function reconcile(lan) {
    for (const [k, grant] of grants) {
      const d = lan?.devices.find(x => x.id === grant.deviceId);
      if (!lan?.running || !d?.allowed || !(grant.relay ? lan.relayReads && d.relayOnline && d.relayLease === grant.lease &&
          (grant.mode !== "write" || (lan.relayWrites && d.relayInteractive)) : d.online) ||
          (grant.active && !published(d, grant))) {
        grants.delete(k);
      } else if (published(d, grant)) grant.active = true;
    }
  }
  function access(grant, snapshot) {
    if (!grant || grants.get(key(grant.deviceId, grant.sessionId, grant.relay)) !== grant ||
        (grant.relay && grant.mode === "write" && !getLan()?.relayWrites) ||
        !published(device(grant.deviceId, grant.relay), grant)) return null;
    const item = target(grant.sessionId, snapshot);
    try {
      if (item && identity(item.t) === grant.identity && fileKey(grant.file) === grant.fileKey)
        return { ...item.t, transcriptPath: grant.file };
    } catch { /* Removed or replaced transcript. */ }
    revoke(grant.deviceId, grant.sessionId, grant.relay);
    return null;
  }
  function peers() {
    return readSessions().sessions.map(s => ({ ...s, agentPid: readRuntime(s.id)?.agentPid }));
  }
  async function authorize({ id, sessionId, mode, relay = false }, stillValid) {
    if (mode === null) return revoke(id, sessionId, relay);
    const item = target(sessionId);
    const d = device(id, relay);
    const available = relay ? d?.relayLease &&
      (mode === "read" || (mode === "write" && d.relayInteractive && getLan()?.relayWrites)) : ["read", "write"].includes(mode);
    if (!item || !d || confirming || !available) throw Error("Unavailable");
    confirming = { deviceId: id, sessionId, relay, cancelled: false };
    try {
      const name = identity(item.t);
      const deadline = Date.now() + 90000;
      if (!await confirm({ name: d.name, code: d.code, row: item.row, mode, ...(relay ? { relay } : {}) })) return;
      if (confirming.cancelled || Date.now() > deadline || !stillValid()) throw Error("Expired");
      const file = await history.resolve(item.t);
      const original = fileKey(file);
      const pinned = { ...item.t, transcriptPath: file };
      const proof = mode === "write" ? await delivery.bind(pinned, peers()) : null;
      if (mode === "write" && !proof) throw Error("Read only");
      const latest = target(sessionId);
      const current = device(id, relay);
      if (fileKey(file) !== original || confirming.cancelled || !latest || identity(latest.t) !== name || !current || !stillValid() ||
          (relay && current.relayLease !== d.relayLease) || (relay && mode === "write" && (!current.relayInteractive || !getLan()?.relayWrites))) {
        throw Error("Changed");
      }
      const epoch = relay && mode === "write" ? randomBytes(16).toString("hex") : undefined;
      grants.set(key(id, sessionId, relay), { deviceId: id, sessionId, identity: name, mode, relay, file, lease: d.relayLease, epoch,
        proof, fileKey: original, active: false });
      try { dispatch(relay ? { op: "relayHistory", id, sessionId, allowed: true, lease: d.relayLease,
        ...(epoch ? { mode, epoch } : {}) } : { op: "chat", id, sessionId, mode }); }
      catch (error) {
        invalidate(id, sessionId, relay);
        throw error;
      }
    } finally { confirming = null; }
  }
  async function request(r) {
    const grant = grants.get(key(r.deviceId, r.sessionId, r.relay === true));
    try {
      if (r.relay === true && (!r.lease || grant?.lease !== r.lease || r.includeActivity === true ||
          (grant?.mode === "write" && (!r.relayEpoch || grant.epoch !== r.relayEpoch)))) return denied;
      const t = access(grant);
      if (!t) return denied;
      if (r.op === "history") {
        const page = await history.page(t, { before: r.before, ...(r.includeActivity === true ? { includeActivity: true } : {}) });
        return access(grant) ? { ok: true, ...page } : denied;
      }
      if (grant.mode !== "write" || !/^[a-f0-9]{32}$/.test(r.operationId)) return denied;
      if (r.op === "result") return { ok: true, status: ledger.result(r) };
      if (r.op !== "send" || typeof r.text !== "string" || !r.text.trim() || r.text.length > 4000 ||
          /[\p{Cc}\p{Cf}]/u.test(r.text.replace(/[\n\t]/g, ""))) return denied;
      if (busy.has(r.sessionId)) return { ok: false, error: "busy" };
      const deadline = Date.now() + 5500;
      const validate = async () => {
        const snapshot = readSessions();
        const current = access(grant, snapshot);
        if (!current || Date.now() >= deadline) return false;
        const waiting = pending?.();
        if (!Array.isArray(waiting)) return false;
        const { active, ambiguous } = attention(snapshot, waiting);
        return !active.has(current.id) && !ambiguous.has(current.id) && !marked(current) && !recentNotice(current)
          && (t.agentId !== "claude-code" || (current.state === "idle" && current.badge === "done" &&
            peers().filter(other => other.agentPid === current.agentPid).length === 1));
      };
      const complete = ledger.claim(r);
      if (!complete) return { ok: true, status: ledger.result(r) };
      busy.add(r.sessionId);
      let status = "unknown";
      try {
        status = await validate() ? await delivery.send(t, peers(), grant.proof, r.text, validate, peers) : "failed";
        complete(status);
      } catch { status = "unknown"; }
      finally { busy.delete(r.sessionId); }
      return { ok: true, status };
    } catch { return unavailable; }
  }
  function projectScope(deviceId, sessionId) {
    const grant = grants.get(key(deviceId, sessionId, false));
    if (grant?.mode !== "write") return null;
    const target = access(grant);
    if (!target) return null;
    return { cwd: target.cwd, valid: () => access(grant)?.cwd === target.cwd };
  }

  return { listed, reconcile, authorize, request, projectScope, invalidate,
    invalidateRelay: () => invalidate(undefined, undefined, true) };
}

module.exports = { createChat };
