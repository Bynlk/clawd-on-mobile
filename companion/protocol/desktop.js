"use strict";

// In-memory simulator only. One instance represents one already authenticated
// device/computer association. No transport, credentials, agent or filesystem.
const LIMIT = 256;
const PAGE = 64;
const TARGET = ["computer", "environment", "agent", "profile", "session", "generation"];
const error = code => ({ type: "error", code });
const record = value => !!value && Object.getPrototypeOf(value) === Object.prototype;
const id = value => typeof value === "string" && /^[A-Za-z0-9_-]{1,64}$/.test(value);
const count = value => Number.isSafeInteger(value) && value >= 0;
const exact = (obj, keys) => record(obj) && keys.length === Object.keys(obj).length
  && keys.every(key => Object.hasOwn(obj, key));

function capabilities(list) {
  return Array.isArray(list) && list.length <= 32 && list.every(id) && new Set(list).size === list.length;
}

function validTarget(target) {
  return exact(target, TARGET) && TARGET.slice(0, -1).every(key => id(target[key]))
    && count(target.generation) && target.generation > 0;
}

function validSend(req) {
  return exact(req, ["type", "target", "operationId", "deadline", "text"])
    && id(req.operationId) && count(req.deadline)
    && typeof req.text === "string" && req.text.length <= 4096 && req.text.trim().length > 0
    && !req.text.includes("\0") && req.text.isWellFormed() && Buffer.byteLength(req.text) <= 4096;
}

function createDesktop({ computer, device, now = Date.now }) {
  if (!id(computer) || !id(device) || typeof now !== "function") throw new TypeError("Invalid binding");
  const target = { computer, environment: "local", agent: "codex", profile: "default", session: "thread-1", generation: 1 };
  const operations = new Map();
  const events = [];
  let deliveries = 0;
  let revoked = false;
  let pending = false;
  let deviceGrants = ["read", "send"];
  let sessionGrants = ["read", "send"];

  function allowed(requested) {
    const can = name => requested.includes(name) && deviceGrants.includes(name) && sessionGrants.includes(name);
    if (revoked || !can("read")) return [];
    return can("send") && !pending ? ["read", "send"] : ["read"];
  }

  function receipt(operationId, status) {
    return { type: "receipt", target: { ...target }, operationId, status };
  }

  function append(operationId, status) {
    const seq = events.length + 1;
    const event = { id: "event-" + seq, seq, time: now(), operationId, status };
    if (status === "completed") event.reply = "hello from " + computer;
    events.push(event);
    operations.get(operationId).status = status;
    return receipt(operationId, status);
  }

  // The harness alone can drive a simulated agent, never an incoming request.
  function advance(operationId, next) {
    const op = operations.get(operationId);
    if (!op || op.generation !== target.generation) return false;
    if (op.status === "queued" && ["running", "failed"].includes(next)) return append(operationId, next);
    if (op.status === "running" && ["completed", "failed"].includes(next)) return append(operationId, next);
    return false;
  }

  function connect() {
    let closed = false;
    let negotiated = null;
    let generation;
    function hello(req) {
      negotiated = null;
      if (!count(req.major) || !count(req.minor) || !capabilities(req.capabilities)
          || Object.hasOwn(req, "device") || Object.hasOwn(req, "target")) return error("INVALID_REQUEST");
      if (req.major !== 1) return error("INCOMPATIBLE");
      generation = target.generation;
      negotiated = allowed(req.capabilities);
      return {
        type: "welcome", major: 1, minor: 0, hostApi: 1, pluginVersion: "0.1.0", device,
        sessions: negotiated.length ? [{ target: { ...target }, project: "Atlas", capabilities: [...negotiated] }] : [],
      };
    }

    function request(req) {
      if (closed) return error("DISCONNECTED");
      if (revoked) return error("DENIED");
      if (!record(req)) return error("INVALID_REQUEST");
      if (req.type === "hello") return hello(req);
      if (!negotiated) return error("HELLO_REQUIRED");
      const granted = allowed(negotiated);
      if (!granted.includes("read")) return error("DENIED");
      if (!validTarget(req.target)) return error("INVALID_REQUEST");
      if (TARGET.some(key => key !== "generation" && target[key] !== req.target[key])) return error("WRONG_TARGET");
      if (generation !== target.generation || req.target.generation !== generation) return error("STALE_GENERATION");

      if (req.type === "replay") {
        if (!exact(req, ["type", "target", "after"]) || !count(req.after)) return error("INVALID_REQUEST");
        if (req.after > events.length) return error("INVALID_CURSOR");
        const page = events.slice(req.after, req.after + PAGE).map(event => ({ ...event }));
        return { type: "events", target: { ...target }, cursor: req.after + page.length, events: page };
      }

      const { operationId } = req;
      if (!id(operationId)) return error("INVALID_REQUEST");
      const op = operations.get(operationId);
      if (req.type === "query") {
        if (!exact(req, ["type", "target", "operationId"])) return error("INVALID_REQUEST");
        if (op && op.generation !== generation) return error("CONFLICT");
        if (!op) {
          // An unresolved ID is query-only. Never reinterpret it as a fresh send.
          if (operations.size >= LIMIT) return error("CAPACITY");
          operations.set(operationId, { generation, status: "unknown" });
        }
        return receipt(operationId, op?.status ?? "unknown");
      }

      if (req.type !== "send" || !validSend(req)) return error("INVALID_REQUEST");
      if (pending) return error("APPROVAL_PENDING");
      if (!granted.includes("send")) return error("DENIED");
      if (op) {
        if (op.generation !== generation || op.text !== req.text || op.deadline !== req.deadline) {
          return error("CONFLICT");
        }
        return receipt(operationId, op.status);
      }
      if (req.deadline <= now()) return error("EXPIRED");
      // Never evict an old receipt to make space for another write.
      if (operations.size >= LIMIT) return error("CAPACITY");
      operations.set(operationId, { generation, text: req.text, deadline: req.deadline });
      deliveries++;
      return append(operationId, "queued");
    }
    return { request, close() { closed = true; } };
  }

  return {
    connect, advance, deliveries: () => deliveries,
    revoke() { revoked = true; },
    setPermissions(list) {
      if (!capabilities(list)) throw new TypeError("Invalid device grants");
      deviceGrants = [...list];
    },
    setSessionPermissions(list) {
      if (!capabilities(list)) throw new TypeError("Invalid session grants");
      sessionGrants = [...list];
    },
    setAwaitingApproval(value) {
      if (typeof value !== "boolean") throw new TypeError("Expected boolean");
      pending = value;
    },
    restart() {
      target.generation++;
      pending = false;
      events.length = 0;
    },
  };
}

module.exports = { createDesktop };
