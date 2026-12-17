"use strict";

const { EventEmitter } = require("node:events");
const seenByClient = new WeakMap();

// Host-only identity check, not an authorization or a permission response API.
// Keep the client and the original entry entirely inside the host process.
const identityFields = [
  "sessionId", "rawSessionId", "agentId", "profileId", "codexProfileId",
  "host", "platform", "wslDistro", "subagentId", "agentPid", "sourcePid",
];

function createApprovalBinder({ client, pending, isPermissionEntryLive }) {
  if (!client || typeof client !== "object" || typeof pending !== "function" ||
      typeof isPermissionEntryLive !== "function") throw TypeError("Invalid approval dependencies");
  let seen = seenByClient.get(client);
  if (!seen) {
    seen = new WeakSet();
    seenByClient.set(client, seen);
  }

  function lookup(signal) {
    if (signal.aborted) return null;
    const entries = pending();
    if (!Array.isArray(entries)) return null;
    let match = null;
    for (const entry of entries) {
      const requests = entry?.remoteApprovalRequests;
      if (requests == null) continue;
      if (!Array.isArray(requests)) return null;
      for (const request of requests) {
        if (request?.signal !== signal) continue;
        if (match || request.client !== client || request.controller?.signal !== signal) return null;
        match = { entry, request };
      }
    }
    if (!match) return null;
    const res = match.entry.res;
    if (!(res instanceof EventEmitter) || typeof res.on !== "function" || typeof res.removeListener !== "function" ||
        res.closed || res.destroyed || res.headersSent || res.writableEnded || res.writableFinished) return null;
    return match;
  }

  return async function bind(signal) {
    let candidates;
    try {
      if (!(signal instanceof AbortSignal) || signal.aborted || seen.has(signal)) return null;
      seen.add(signal);
      // The entry is already pending at callback time. A replacement inserted
      // before the registration microtask must not become a candidate.
      const entries = pending();
      if (!Array.isArray(entries)) return null;
      candidates = new Set(entries);
    } catch { return null; }
    // bb0f7767 registers the remote request immediately AFTER calling the
    // client. The first unique remote record is trusted at this boundary;
    // its object identity cannot be pinned before upstream creates it.
    await Promise.resolve();
    let entry, request, res, identity;
    let valid = true;
    function cleanup() {
      // Cleanup on a broken stream must not interrupt other upstream clients.
      try { signal.removeEventListener("abort", invalidate); } catch {}
      try { res?.removeListener("close", invalidate); } catch {}
      try { res?.removeListener("finish", invalidate); } catch {}
    }
    function invalidate() {
      if (!valid) return;
      valid = false;
      cleanup();
    }
    function live() {
      if (!valid) return false;
      try {
        const current = isPermissionEntryLive(entry) === true ? lookup(signal) : null;
        if (current?.entry === entry && current.request === request && entry.res === res &&
            identityFields.every((field, i) => entry[field] === identity[i]) &&
            !signal.aborted && valid) return true;
      } catch { /* Lost registry or liveness probe. */ }
      invalidate();
      return false;
    }
    try {
      const original = lookup(signal);
      if (!original || !candidates.has(original.entry)) return null;
      candidates = null;
      ({ entry, request } = original);
      res = entry.res;
      identity = identityFields.map(field => entry[field]);
      signal.addEventListener("abort", invalidate, { once: true });
      // Avoid EventEmitter.once's implicit removeListener outside our guard.
      if (valid) res.on("close", invalidate);
      if (valid) res.on("finish", invalidate);
      if (!res.listeners("close").includes(invalidate) || !res.listeners("finish").includes(invalidate) || !live()) {
        valid = false;
        cleanup();
        return null;
      }
    } catch {
      valid = false;
      cleanup();
      return null;
    }
    return Object.freeze({ live, matches: candidate => live() && candidate === entry, invalidate });
  };
}

module.exports = { createApprovalBinder };
