"use strict";

const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const os = require("node:os");
const tls = require("node:tls");
const net = require("node:net");
const { forge, qr } = require("./lan-deps");

const LIMIT = 65536;
const ACTIVITIES = new Set(["attention", "interrupted", "running", "done", "idle"]);
const random = size => crypto.randomBytes(size).toString("hex");
const digest = data => crypto.createHash("sha256").update(data).digest("hex");
const secret = s => typeof s === "string" && /^[0-9a-f]{64}$/.test(s);
const label = (s, max = 64) => typeof s === "string" && s.trim().length > 0 && s.length <= max
  && s.isWellFormed() && !/[\p{Cc}\p{Cf}\\/]/u.test(s);
const failure = error => ({ v: 1, ok: false, error });

function privateIPv4(host) {
  return net.isIPv4(host) && /^(10\.|172\.(1[6-9]|2\d|3[01])\.|192\.168\.)/.test(host);
}

function identity() {
  const { privateKey, publicKey } = crypto.generateKeyPairSync("rsa", {
    modulusLength: 2048,
    publicKeyEncoding: { type: "spki", format: "pem" },
    privateKeyEncoding: { type: "pkcs1", format: "pem" }
  });
  const cert = forge.pki.createCertificate();
  cert.publicKey = forge.pki.publicKeyFromPem(publicKey);
  cert.serialNumber = "01" + random(15);
  cert.validity.notBefore = new Date(Date.now() - 86400000);
  cert.validity.notAfter = new Date(Date.now() + 3650 * 86400000);
  cert.setSubject([{ name: "commonName", value: "Clawd Companion" }]);
  cert.setIssuer(cert.subject.attributes);
  cert.setExtensions([
    { name: "basicConstraints", cA: false },
    { name: "keyUsage", digitalSignature: true, keyEncipherment: true },
    { name: "extKeyUsage", serverAuth: true }
  ]);
  cert.sign(forge.pki.privateKeyFromPem(privateKey), forge.md.sha256.create());
  return { key: privateKey, cert: forge.pki.certificateToPem(cert), devices: [] };
}

// Only the host may supply summaries. Never serialize the original row or its extra fields.
function summaries(rows, withActivity = false) {
  if (!Array.isArray(rows)) return [];
  const result = [];
  const seen = new Set();
  let remaining = LIMIT - 1024;
  for (const row of rows) {
    if (!row) continue;
    const { id, agent, project, title, updatedAtMillis } = row;
    if (typeof id !== "string" || !/^[A-Za-z0-9_-]{1,64}$/.test(id) || seen.has(id)
      || !label(agent) || !label(project) || !label(title, 120)
      || !Number.isSafeInteger(updatedAtMillis) || updatedAtMillis < 0) continue;
    const item = { id, agent, project, title, updatedAtMillis };
    const activity = withActivity && row.activity;
    if (ACTIVITIES.has(activity)) item.activity = activity;
    remaining -= Buffer.byteLength(JSON.stringify(item)) + 1;
    if (remaining < 0 || result.length >= 64) break;
    seen.add(id);
    result.push(item);
  }
  return result;
}

function createLan({ dir, onChange = () => {}, allowLoopback = false, now = Date.now, codec }) {
  const file = path.join(dir, "lan.json");
  const name = label(os.hostname()) ? os.hostname() : "Clawd";
  const sockets = new Set();
  const presence = new Map();
  // The persistent device record and all desktop snapshots must remain body-free.
  const replies = new Map();
  let state, server, invitation, timer;
  let pin = "";
  let sessions = [];
  let sessionsWithActivity = [];
  let lifecycle = Promise.resolve();

  function save(next) {
    const tmp = file + "." + random(8);
    const json = JSON.stringify(next);
    fs.writeFileSync(tmp, codec ? codec.encode(json) : json, { mode: 0o600, flag: "wx", flush: true });
    try {
      fs.renameSync(tmp, file);
    } finally {
      fs.rmSync(tmp, { force: true });
    }
    state = next;
  }

  function load() {
    if (state) return;
    fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
    if (fs.existsSync(file)) {
      const raw = fs.readFileSync(file, "utf8");
      const data = JSON.parse(codec ? codec.decode(raw) : raw);
      if (!Array.isArray(data.devices) || data.devices.length > 32 || !data.devices.every(d =>
        secret(d.hash) && label(d.name) && typeof d.allowed === "boolean"
        && typeof d.id === "string" && /^[0-9a-f]{32}$/.test(d.id)
        && Number.isSafeInteger(d.pairedAt) && Number.isSafeInteger(d.lastSeen))) throw Error("Invalid devices");
      for (const key of ["id", "hash"]) {
        if (new Set(data.devices.map(d => d[key])).size !== data.devices.length) throw Error("Duplicate device");
      }
      for (const d of data.devices) d.activity = d.allowed && d.activity === true;
      tls.createSecureContext({ key: data.key, cert: data.cert });
      state = data;
    } else save(identity());
    pin = digest(new crypto.X509Certificate(state.cert).raw);
  }

  function dropReply(id) {
    clearTimeout(replies.get(id)?.timer);
    replies.delete(id);
  }

  function currentReply(device) {
    const reply = replies.get(device.id)?.value;
    if (reply && (now() >= reply.expires || now() - device.lastSeen >= 16000)) {
      dropReply(device.id);
      return undefined;
    }
    return reply;
  }

  function syncResponse(device, reply) {
    const rows = device.activity ? sessionsWithActivity : sessions;
    return { v: 1, ok: true, name, sessions: device.allowed ? rows : [], allowed: device.allowed, reply };
  }

  function canShare(device, reply) {
    if (!device?.allowed || !presence.has(device.id) || now() - device.lastSeen >= 16000) return false;
    const response = syncResponse(device, reply);
    return response.sessions.some(row => row.id === reply.sessionId)
      && Buffer.byteLength(JSON.stringify(response)) + 1 <= LIMIT;
  }

  function pruneReplies() {
    const count = replies.size;
    for (const [id, { value }] of replies) {
      const device = state.devices.find(d => d.id === id);
      if (now() >= value.expires || !canShare(device, value)) dropReply(id);
    }
    return count !== replies.size;
  }

  function shareReply(id, { sessionId, text, truncated, updatedAtMillis }) {
    if (typeof text !== "string" || text.length > 2048 || !text.trim() || !text.isWellFormed()
      || /[\p{Cc}\p{Cf}]/u.test(text.replace(/[\n\t]/g, "")) || typeof truncated !== "boolean"
      || !Number.isSafeInteger(updatedAtMillis) || updatedAtMillis < 0) throw Error("Invalid reply");
    const value = { sessionId, text, truncated, updatedAtMillis, expires: now() + 300000 };
    if (!canShare(state?.devices.find(d => d.id === id), value)) throw Error("Reply unavailable");
    dropReply(id);
    const timer = setTimeout(() => { dropReply(id); publish(); }, 300000);
    replies.set(id, { value, timer: timer.unref() });
    return publish();
  }

  function snapshot() {
    const address = server?.address();
    return {
      running: !!address, host: address?.address || "", port: address?.port || 0, pin, name,
      devices: (state?.devices || []).map(({ id, name, allowed, activity, pairedAt, hash, lastSeen }) => ({
        id, name, allowed, activity, pairedAt, code: hash.slice(0, 12),
        replySessionId: currentReply({ id, lastSeen })?.sessionId ?? null,
        online: presence.has(id), lastSeen: presence.has(id) ? lastSeen : 0
      })),
      invite: invitation && now() < invitation.expires ? { ...invitation.display } : null
    };
  }

  function publish() {
    const value = snapshot();
    try { onChange(value); } catch { /* The window can close independently. */ }
    return value;
  }

  function clearInvite() {
    clearTimeout(timer);
    invitation = null;
  }

  function offline(id) {
    dropReply(id);
    clearTimeout(presence.get(id));
    presence.delete(id);
  }

  function seen(device) {
    clearTimeout(presence.get(device.id));
    device.lastSeen = now();
    const deadline = setTimeout(() => {
      offline(device.id);
      publish();
    }, 16000);
    presence.set(device.id, deadline.unref());
  }

  async function invite() {
    const address = server?.address();
    if (!address) throw Error("Offline");
    const token = random(32);
    const expires = now() + 120000;
    const text = JSON.stringify({ v: 1, host: address.address, port: address.port, pin, name, token, expires });
    const code = qr(0, "M");
    code.addData(Buffer.from(text).toString("latin1"), "Byte");
    code.make();
    const display = { qr: code.createDataURL(5, 20), expires };
    if (allowLoopback && address.address === "127.0.0.1") display.text = text;
    clearInvite();
    invitation = { hash: digest(token), expires, display, attempts: 5 };
    timer = setTimeout(() => { clearInvite(); publish(); }, 120000);
    timer.unref();
    return publish();
  }

  function update(id, change) {
    const device = state?.devices.find(d => d.id === id);
    if (!device) throw Error("Unknown device");
    if (change?.activity && !device.allowed) throw Error("Summary permission required");
    const devices = change ? state.devices.map(d => d.id === id ? { ...d, ...change } : d)
      : state.devices.filter(d => d.id !== id);
    save({ ...state, devices });
    if (!change) offline(id);
    else pruneReplies();
    return publish();
  }

  function handle(req) {
    if (!req || typeof req !== "object" || Array.isArray(req)) return failure("invalid");
    if (req.v !== 1) return failure("version");
    const pair = req.op === "pair";
    if (!secret(req.key) || Object.keys(req).length !== (pair ? 5 : 3)) return failure("invalid");
    const hash = digest(req.key);
    const device = state.devices.find(d => d.hash === hash);
    const response = { v: 1, ok: true, name, sessions: [] };
    if (pair) {
      if (!label(req.name) || !secret(req.token)) return failure("invalid");
      if (!invitation || now() >= invitation.expires) return failure("expired");
      if (invitation.hash !== digest(req.token) || device) return failure("invalid");
      if (state.devices.length >= 32) return failure("busy");
      const entry = { id: random(16), hash, name: req.name, allowed: false, activity: false, pairedAt: now(), lastSeen: now() };
      save({ ...state, devices: [...state.devices, entry] });
      seen(entry);
      clearInvite();
      publish();
    } else {
      if (req.op !== "sync" && req.op !== "forget") return failure("invalid");
      if (!device) return failure("revoked");
      if (req.op === "forget") update(device.id);
      else {
        // Check stale presence before a reconnect can extend it.
        const reply = currentReply(device);
        seen(device);
        publish();
        return syncResponse(device, reply);
      }
    }
    return response;
  }

  function accept(socket) {
    const buffer = Buffer.alloc(LIMIT);
    let length = 0;
    socket.on("error", () => socket.destroy());
    socket.on("data", chunk => {
      if (length + chunk.length > LIMIT) return socket.destroy();
      length += chunk.copy(buffer, length);
      const end = chunk.indexOf(10);
      if (end < 0) return;
      socket.pause();
      if (end !== chunk.length - 1) return socket.destroy();
      let request;
      try { request = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(buffer.subarray(0, length))); }
      catch { return socket.destroy(); }
      let response;
      try { response = handle(request); } catch { response = failure("busy"); }
      if (request?.op === "pair" && !response.ok && invitation && --invitation.attempts === 0) {
        clearInvite();
        publish();
        response = failure("busy");
      }
      socket.end(JSON.stringify(response) + "\n");
    });
  }

  async function close() {
    clearInvite();
    for (const id of presence.keys()) offline(id);
    sessions = [];
    sessionsWithActivity = [];
    if (server) {
      const closed = new Promise(resolve => server.close(resolve));
      server = null;
      for (const socket of sockets) socket.destroy();
      await closed;
    }
    return publish();
  }

  async function listen(host, port) {
    if (!(allowLoopback && host === "127.0.0.1") && !privateIPv4(host)) throw Error("Private IPv4 required");
    if (!Number.isInteger(port) || port < 0 || port > 65535) throw Error("Invalid port");
    if (server) await close();
    load();
    const next = tls.createServer({ key: state.key, cert: state.cert, minVersion: "TLSv1.2", handshakeTimeout: 5000 }, accept);
    next.maxConnections = 32;
    next.on("connection", socket => {
      sockets.add(socket);
      const deadline = setTimeout(() => socket.destroy(), 10000);
      deadline.unref();
      socket.once("close", () => { clearTimeout(deadline); sockets.delete(socket); });
    });
    await new Promise((resolve, reject) => {
      next.once("error", reject);
      next.listen({ host, port, exclusive: true }, () => {
        next.off("error", reject);
        next.on("error", () => { if (server === next) enqueue(close); });
        resolve();
      });
    });
    server = next;
    return publish();
  }

  function enqueue(action) {
    const result = lifecycle.then(action);
    lifecycle = result.catch(() => {});
    return result;
  }

  return {
    start: (host, port = 0) => enqueue(() => listen(host, port)),
    stop: () => enqueue(close),
    invite, snapshot, shareReply,
    clearReply(id) {
      dropReply(id);
      return publish();
    },
    revoke: id => update(id),
    grant(id, allowed) {
      if (typeof allowed !== "boolean") throw TypeError("Expected boolean");
      return update(id, allowed ? { allowed } : { allowed, activity: false });
    },
    activity(id, allowed) {
      if (typeof allowed !== "boolean") throw TypeError("Expected boolean");
      return update(id, { activity: allowed });
    },
    setSessions(rows) {
      // Budget each permission scope separately so status changes cannot truncate basic summaries.
      sessions = summaries(rows);
      sessionsWithActivity = summaries(rows, true);
      if (pruneReplies()) publish();
    }
  };
}

module.exports = { createLan, privateIPv4 };
