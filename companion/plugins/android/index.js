"use strict";

const { serve } = require("../../sdk/lifecycle");
const path = require("node:path");
const { randomBytes } = require("node:crypto");

const pending = new Map();
async function requestHost(send, request, signal) {
  const requestId = randomBytes(16).toString("hex");
  try {
    return await new Promise((resolve, reject) => {
      pending.set(requestId, resolve);
      signal.addEventListener("abort", () => reject(Error("Timeout")), { once: true });
      send({ type: "android:request", requestId, request });
    });
  } finally {
    pending.delete(requestId);
  }
}

// Loading the extension does not open a socket or read a profile.
let lan;
let stopRelay;
let relayAcceptor;
let relayNotices = false;
let relayReads = false;
let relayWrites = false;
let decisionRoute = null;
function closeRelay() {
  stopRelay?.();
  relayAcceptor?.close();
  relayAcceptor = undefined;
  stopRelay = undefined;
  relayNotices = false;
  relayReads = false;
  relayWrites = false;
  decisionRoute = null;
}
let queue = Promise.resolve();
serve((message, send) => {
  if (message?.type !== "android:control") return false;
  const { op, host, id, allowed, rows } = message;
  const emit = (value, failed = false) => {
    if (!value?.running) closeRelay();
    send({ type: "android:state", value: value ? { ...value, relayActive: Boolean(stopRelay), relayNotices, relayReads,
      relayWrites, ...(decisionRoute ? { decisionRoute } : {}) } : null, failed });
  };
  queue = queue.then(async () => {
    if (op === "response") {
      pending.get(message.requestId)?.(message.response);
    } else if (op === "start") {
      closeRelay();
      const dir = process.argv[2];
      if (!dir || !path.isAbsolute(dir)) throw Error("Missing profile");
      lan ??= require("./lan").createLan({ dir, onChange: emit,
        requestChat: (request, signal) => requestHost(send, request, signal),
        requestPet: (deviceId, signal) => requestHost(send, { op: "pet", deviceId }, signal),
        requestNoticeState: (deviceId, signal) => requestHost(send, { op: "noticeState", deviceId }, signal),
        requestDecisionNotice: (deviceId, signal, route, claude) => requestHost(send, {
          op: claude ? "claudeNoticeState" : "decisionNoticeState", deviceId,
          ...(route ? { decisionRoute: route } : {}) }, signal),
        requestQuestion: (request, signal) => requestHost(send, request, signal),
        codec: require("./codec").profileCodec(message.profileKey) });
      await lan.start(host, 39847);
    } else if (op === "stop") {
      closeRelay();
      await lan.stop();
    } else if (op === "relayStart") {
      closeRelay();
      const notices = message.endpoint?.backgroundNotices === true;
      const allowReads = message.endpoint?.readHistory === true;
      const allowWrites = allowReads && message.endpoint?.writeChat === true;
      decisionRoute = message.decisionRoute ?? null;
      relayAcceptor = lan.relayAcceptor(notices, allowReads, allowWrites, decisionRoute, message.endpoint);
      try { stopRelay = require("../../relay/desktop").offerSummaries(message.endpoint, relayAcceptor); }
      catch (error) { closeRelay(); throw error; }
      relayNotices = notices;
      relayReads = allowReads;
      relayWrites = allowWrites;
      emit(lan.snapshot());
    } else if (op === "shareRelayProfile") {
      relayAcceptor.shareProfile(id, message.lease, message.profile);
    } else if (op === "cancelRelayProfile") {
      relayAcceptor?.cancelProfile(id);
    } else if (op === "relayStop") {
      closeRelay();
      emit(lan?.snapshot());
    }
    else if (op === "invite") await lan.invite();
    else if (op === "revoke") lan.revoke(id);
    else if (op === "retrySave") lan.retrySave();
    else if (op === "grant") lan.grant(id, allowed);
    else if (op === "activity") lan.activity(id, allowed);
    else if (op === "chat") lan.chat(id, message.sessionId, message.mode);
    else if (op === "relayHistory") lan.shareRelayHistory(id, message.sessionId, allowed, message.lease, message.mode, message.epoch);
    else if (op === "shareReply") lan.shareReply(id, message.reply);
    else if (op === "clearReply") lan.clearReply(id);
    else if (op === "sessions") lan?.setSessions(rows);
    else throw Error("Unknown command");
  }).catch(() => emit(lan?.snapshot(), true));
  return true;
});
