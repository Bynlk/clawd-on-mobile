"use strict";

const { randomBytes } = require("node:crypto");

// Foreground relay presence is evidence for that route only. It must never
// make a phone online for LAN chat, replies, or approvals.
function createRelayHistory(now, changed) {
  const visits = new Map();
  let closed = false;

  function expire(id, visit) {
    if (visits.get(id) !== visit) return;
    clearTimeout(visit.timer);
    visits.delete(id);
  }

  function current(device) {
    const visit = device && visits.get(device.id);
    if (!visit) return null;
    if (!device.allowed || visit.device !== device || now() >= visit.until) {
      expire(device.id, visit);
      return null;
    }
    return visit;
  }

  function mark(device) {
    if (closed || !device.allowed) return false;
    const previous = current(device);
    const visit = previous ?? { device, lease: randomBytes(16).toString("hex"), grants: new Map() };
    clearTimeout(visit.timer);
    visit.until = now() + 16000;
    visits.set(device.id, visit);
    visit.timer = setTimeout(() => {
      expire(device.id, visit);
      changed();
    }, 16000).unref();
    return !previous;
  }

  function grant(device, id, allowed, lease) {
    const visit = current(device);
    if (!allowed) return visit?.grants.delete(id);
    if (!visit || lease !== visit.lease) throw Error("Relay history unavailable");
    visit.grants.set(id, { epoch: randomBytes(16).toString("hex") });
  }

  function prune(devices, visible) {
    let removed = false;
    for (const [id, visit] of visits) {
      const device = devices.find(entry => entry.id === id);
      if (!current(device)) {
        expire(id, visit);
        removed = true;
      } else for (const sessionId of visit.grants.keys()) {
        if (!visible(device, sessionId)) {
          visit.grants.delete(sessionId);
          removed = true;
        }
      }
    }
    return removed;
  }

  function close() {
    closed = true;
    for (const [id, visit] of visits) expire(id, visit);
  }

  return { mark, current, grant, prune, close };
}

module.exports = { createRelayHistory };
