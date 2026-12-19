"use strict";

const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const os = require("node:os");
const tls = require("node:tls");
const net = require("node:net");
const { forge, qr } = require("./lan-deps");
const { createRelayHistory } = require("./relay-history");

const LIMIT = 65536;
const CHAT_EPOCH_BYTES = 16;
const CHAT_ROW_OVERHEAD = ',"chat":"write","chatEpoch":""'.length + CHAT_EPOCH_BYTES * 2;
const ACTIVITIES = new Set(["attention", "interrupted", "running", "done", "idle"]);
const PET_STATES = new Set(["idle", "thinking", "working", "juggling", "sweeping", "carrying",
  "notification", "error", "attention"]);
const random = size => crypto.randomBytes(size).toString("hex");
const digest = data => crypto.createHash("sha256").update(data).digest("hex");
const secret = s => typeof s === "string" && /^[0-9a-f]{64}$/.test(s);
const label = (s, max = 64) => typeof s === "string" && s.trim().length > 0 && s.length <= max
  && s.isWellFormed() && !/[\p{Cc}\p{Cf}\\/]/u.test(s);
const labelText = (s, max) => typeof s === "string" && s.length > 0 && s.length <= max && s === s.trim()
  && s.isWellFormed() && !/[\p{Cc}\p{Cf}]/u.test(s);
const failure = error => ({ v: 1, ok: false, error });
const cursor = s => typeof s === "string" && /^[0-9a-f]{48}$/.test(s);
const validText = (s, limit) => typeof s === "string" && s.length <= limit && s.trim().length > 0
  && s.isWellFormed() && !/[\p{Cc}\p{Cf}]/u.test(s.replace(/[\n\t]/g, ""));
const errors = new Set(["denied", "busy", "offline", "invalid", "unavailable", "revoked"]);
const toolKinds = new Set(["command", "read", "edit", "search", "other"]);

function chatRequest(req, deviceId) {
  const { op, sessionId, before, operationId, text } = req;
  if (typeof sessionId !== "string" || !/^[A-Za-z0-9_-]{1,64}$/.test(sessionId)) return;
  const hasEpoch = Object.hasOwn(req, "chatEpoch");
  const hasActivity = Object.hasOwn(req, "activity");
  if (hasActivity && (op !== "history" || req.activity !== true)) return;
  if (hasEpoch && (typeof req.chatEpoch !== "string" || !/^[a-f0-9]{32}$/.test(req.chatEpoch))) return;
  const size = Object.keys(req).length - (hasEpoch ? 1 : 0) - (hasActivity ? 1 : 0);
  const base = { op, sessionId, deviceId, ...(hasActivity ? { includeActivity: true } : {}) };
  if (op === "history") {
    if (size === 4 || (size === 5 && before === null)) return base;
    if (size === 5 && cursor(before)) return { ...base, before };
    return;
  }
  if (typeof operationId !== "string" || !/^[0-9a-f]{32}$/.test(operationId)) return;
  if (op === "result" && size === 5) return { ...base, operationId };
  if (op === "send" && size === 6 && validText(text, 4000)) {
    return { ...base, operationId, text };
  }
}

function chatResponse(op, response, includeActivity) {
  if (response?.ok === false && errors.has(response.error)) return failure(response.error);
  if (response?.ok !== true) throw Error("Invalid response");
  if (op !== "history") {
    if (!["queued", "unknown", "failed"].includes(response.status)) throw Error("Invalid status");
    return { v: 1, ok: true, status: response.status };
  }
  const { before, messages } = response;
  if (!Array.isArray(messages) || messages.length > 50 || (before !== null && (!messages.length || !cursor(before)))) {
    throw Error("Invalid page");
  }
  const ids = new Set();
  const messagesOut = messages.map(({ id, role, text, at, truncated }) => {
    if (typeof id !== "string" || !/^[0-9a-f]{32}$/.test(id) || ids.has(id) || !["user", "assistant"].includes(role)
      || !validText(text, 4096) || !Number.isSafeInteger(at) || at < 0 || typeof truncated !== "boolean") {
      throw Error("Invalid message");
    }
    ids.add(id);
    return { id, role, text, at, truncated };
  });
  const result = { v: 1, ok: true, before, messages: messagesOut };
  if (includeActivity) {
    if (response.activity === undefined) return failure("invalid");
    if (!Array.isArray(response.activity) || response.activity.length > 12) throw Error("Invalid tool activity");
    const seen = new Set();
    result.activity = response.activity.map(({ id, kind, at }) => {
      if (typeof id !== "string" || !/^[0-9a-f]{32}$/.test(id) || seen.has(id) || !toolKinds.has(kind) ||
          !Number.isSafeInteger(at) || at < 0) throw Error("Invalid activity");
      seen.add(id);
      return { id, kind, at };
    });
  }
  return result;
}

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
    remaining -= Buffer.byteLength(JSON.stringify(item)) + 1 + CHAT_ROW_OVERHEAD;
    if (remaining < 0 || result.length >= 64) break;
    seen.add(id);
    result.push(item);
  }
  return result;
}

function createLan({ dir, onChange = () => {}, allowLoopback = false, now = Date.now, codec, requestChat, requestPet, requestDecisionNotice,
  requestNoticeState, requestQuestion }) {
  const file = path.join(dir, "lan.json");
  const name = label(os.hostname()) ? os.hostname() : "Clawd";
  const sockets = new Set();
  const presence = new Map();
  let relayHistory;
  let profileShare;
  // The persistent device record and all desktop snapshots must remain body-free.
  const replies = new Map();
  const chats = new Map();
  const rates = new Map();
  const petRequests = new Map();
  const noticeRequests = new Map();
  const decisionNoticeRequests = new Map();
  const claudeNoticeRequests = new Map();
  let noticeEpochs = new WeakMap();
  let state, server, invitation, timer;
  let unsavedRevocation = false;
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
    unsavedRevocation = false;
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

  function rowsFor(device) {
    if (!device?.allowed) return [];
    return device.activity ? sessionsWithActivity : sessions;
  }

  function syncResponse(device, reply) {
    const grants = chats.get(device.id);
    const rows = rowsFor(device).map(row => {
      const grant = grants?.get(row.id);
      return grant ? { ...row, chat: grant.mode, chatEpoch: grant.epoch } : row;
    });
    return { v: 1, ok: true, name, sessions: rows, allowed: device.allowed, reply };
  }

  function online(device) {
    return device && presence.has(device.id) && now() - device.lastSeen < 16000;
  }

  function chat(id, sessionId, mode) {
    const device = state?.devices.find(d => d.id === id);
    if (mode === null) chats.get(id)?.delete(sessionId);
    else {
      if (!["read", "write"].includes(mode) || !online(device)
        || !rowsFor(device).some(row => row.id === sessionId)) throw Error("Chat unavailable");
      if (!chats.has(id)) chats.set(id, new Map());
      // Object identity distinguishes a fresh grant after revoke/regrant.
      // The epoch detects stale requests. It never grants access on its own.
      chats.get(id).set(sessionId, { mode, epoch: random(CHAT_EPOCH_BYTES) });
      pruneReplies();
    }
    return publish();
  }

  function shareRelayHistory(id, sessionId, allowed, lease, mode = "read", epoch) {
    const device = state?.devices.find(d => d.id === id);
    if (typeof allowed !== "boolean" || !["read", "write"].includes(mode)) throw Error("Invalid relay chat permission");
    if (allowed && (!relayHistory || !rowsFor(device).some(row => row.id === sessionId))) {
      throw Error("Relay history unavailable");
    }
    relayHistory?.grant(device, sessionId, allowed, lease, mode, epoch);
    return publish();
  }

  function pruneChats() {
    let changed = false;
    for (const [id, grants] of chats) {
      const device = state.devices.find(d => d.id === id);
      for (const sessionId of grants.keys()) {
        if (online(device) && rowsFor(device).some(row => row.id === sessionId)) continue;
        grants.delete(sessionId);
        changed = true;
      }
    }
    return changed;
  }

  async function handleChat(req, device, historyRoute = null) {
    const command = chatRequest(req, device?.id);
    if (!command) return failure("invalid");
    if (!device) return failure("revoked");
    const { id } = device;
    const visit = historyRoute?.current(device);
    if (!(historyRoute ? visit : online(device))) return failure("offline");
    const grant = (visit?.grants ?? chats.get(id))?.get(command.sessionId);
    if (!grant || (command.op !== "history" && grant.mode !== "write")) return failure("denied");
    if (visit && command.op !== "history" && (!historyRoute.writesEnabled || !visit.interactive)) return failure("denied");
    // Legacy clients omit the field. Reject stale requests before host dispatch.
    if (Object.hasOwn(req, "chatEpoch") && req.chatEpoch !== grant.epoch) return failure("denied");
    if (visit) {
      command.relay = true;
      command.lease = visit.lease;
      if (grant.mode === "write") command.relayEpoch = grant.epoch;
    }
    if (!requestChat) return failure("unavailable");
    const rate = (visit ? visit.rate : rates.get(id)) ?? { start: now(), count: 0, pending: 0 };
    if (visit) visit.rate = rate;
    else rates.set(id, rate);
    if (now() - rate.start >= 1000) { rate.start = now(); rate.count = 0; }
    if (rate.pending >= 2 || rate.count >= 8) return failure("busy");
    rate.pending++;
    rate.count++;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 7000);
    let result;
    try {
      const expired = new Promise((_, reject) => controller.signal.addEventListener("abort", () => reject(Error("Timeout"))));
      const response = await Promise.race([requestChat(command, controller.signal), expired]);
      result = chatResponse(command.op, response, command.includeActivity === true);
    } catch {
      result = command.op === "history" ? failure("unavailable") : { v: 1, ok: true, status: "unknown" };
    } finally {
      clearTimeout(timeout);
      rate.pending--;
    }
    const current = state.devices.find(d => d.id === id);
    // The CLI may have accepted a send before the grant disappeared.
    const lost = reason => command.op === "send" ? { v: 1, ok: true, status: "unknown" } : failure(reason);
    if (!current) return lost("revoked");
    if (!(historyRoute ? historyRoute.current(current) === visit : online(current))) return lost("offline");
    if ((visit?.grants ?? chats.get(id))?.get(command.sessionId) !== grant) return lost("denied");
    return result;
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
    if (!validText(text, 2048) || typeof truncated !== "boolean"
      || !Number.isSafeInteger(updatedAtMillis) || updatedAtMillis < 0) throw Error("Invalid reply");
    const value = { sessionId, text, truncated, updatedAtMillis, expires: now() + 300000 };
    if (!canShare(state?.devices.find(d => d.id === id), value)) throw Error("Reply unavailable");
    dropReply(id);
    const timer = setTimeout(() => { dropReply(id); publish(); }, 300000);
    replies.set(id, { value, timer: timer.unref() });
    return publish();
  }

  function snapshot() {
    for (const device of state?.devices ?? []) {
      if (presence.has(device.id) && !online(device)) offline(device.id);
    }
    relayHistory?.prune(state?.devices ?? [], (device, sessionId) => rowsFor(device).some(row => row.id === sessionId));
    const address = server?.address();
    return {
      running: !!address, host: address?.address || "", port: address?.port || 0, pin, name, unsavedRevocation,
      devices: (state?.devices || []).map(device => {
        const { id, name, allowed, activity, pairedAt, hash, lastSeen } = device;
        const visit = relayHistory?.current(device);
        return {
          id, name, allowed, activity, pairedAt, code: hash.slice(0, 12),
          ...(profileShare && presence.has(id) ? profileShare.status(id) : {}),
          chats: Object.fromEntries(Array.from(chats.get(id) ?? [], ([sid, grant]) => [sid, grant.mode])),
          ...(relayHistory ? {
            relayOnline: Boolean(visit), relayLease: visit?.lease, relayInteractive: visit?.interactive === true,
            relayReads: Array.from(visit?.grants ?? []).filter(([, grant]) => grant.mode === "read").map(([key]) => key),
            relayWrites: Array.from(visit?.grants ?? []).filter(([, grant]) => grant.mode === "write").map(([key]) => key),
          } : {}),
          replySessionId: currentReply({ id, lastSeen })?.sessionId ?? null,
          online: presence.has(id), lastSeen: presence.has(id) ? lastSeen : 0,
        };
      }),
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
    profileShare?.offline(id);
    chats.delete(id);
    rates.delete(id);
    dropReply(id);
    clearTimeout(presence.get(id));
    presence.delete(id);
  }

  function seen(device) {
    if (!online(device)) offline(device.id);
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
    const next = { ...state, devices };
    // A failed write must never undo a reduction in access. Increases still
    // require a successful atomic save. Every save includes prior reductions.
    if (!change || change.allowed === false || change.activity === false) {
      state = next;
      if (!change) offline(id);
      else { pruneChats(); pruneReplies(); }
      try { save(next); }
      catch (error) {
        unsavedRevocation = true;
        publish();
        throw error;
      }
    } else {
      save(next);
      pruneChats();
      pruneReplies();
    }
    return publish();
  }

  // These background reads do not call seen() or extend foreground leases.
  // Recheck the exact device record and listener after the host round trip.
  async function readWorkState(device, requests, request, format) {
    if (!device) return failure("revoked");
    if (!device.allowed || !device.activity) return failure("denied");
    const listener = server;
    if (!requests.has(device)) {
      const controller = new AbortController();
      const deadline = setTimeout(() => controller.abort(), 2000);
      const expired = new Promise(resolve => controller.signal.addEventListener("abort", () => resolve(null), { once: true }));
      const result = Promise.race([
        Promise.resolve().then(() => request?.(device.id, controller.signal)), expired,
      ]).catch(() => null).finally(() => {
        clearTimeout(deadline);
        if (requests.get(device) === result) requests.delete(device);
      });
      requests.set(device, result);
    }
    const response = await requests.get(device);
    const current = state.devices.find(d => d.id === device.id);
    if (!current) return failure("revoked");
    if (server !== listener || current !== device || !current.allowed || !current.activity ||
        response?.error === "denied") return failure("denied");
    return format(response);
  }

  function handlePet(device) {
    return readWorkState(device, petRequests, requestPet, response => {
      const value = response?.ok === true && PET_STATES.has(response.state) ? response.state : "idle";
      return { v: 1, ok: true, state: value };
    });
  }

  function handleNoticeState(device, epochs = noticeEpochs) {
    return readWorkState(device, noticeRequests, requestNoticeState, response => {
      if (response?.ok !== true || !Array.isArray(response.items) || response.items.length > 64) {
        return failure("unavailable");
      }
      const seenIds = new Set();
      const items = [];
      for (const row of response.items) {
        if (typeof row?.id !== "string" || !/^[A-Za-z0-9_-]{1,64}$/.test(row.id) || seenIds.has(row.id)
          || !ACTIVITIES.has(row.activity)) return failure("unavailable");
        seenIds.add(row.id);
        items.push({ id: row.id, activity: row.activity });
      }
      let epoch = epochs.get(device);
      if (!epoch) epochs.set(device, epoch = random(16));
      return { v: 1, ok: true, epoch, items };
    });
  }

  function handleDecisionNotice(device, route, claude = false) {
    const read = (id, signal) => requestDecisionNotice?.(id, signal, route?.decisionRoute, claude);
    return readWorkState(device, claude ? claudeNoticeRequests : route?.decisionRequests ?? decisionNoticeRequests, read, response => {
      if (route && route !== relayHistory) return failure("denied");
      if (response?.ok !== true || !(response.pending === null || typeof response.pending === "string" &&
          /^[0-9a-f]{32}$/.test(response.pending))) return failure("unavailable");
      return { v: 1, ok: true, pending: response.pending };
    });
  }

  function questionDisplay(item, varied) {
    const { question, options, multiple, freeText } = item ?? {};
    if (!labelText(question, 400) || !Array.isArray(options) || options.length < 2 || options.length > 8
      || (varied && typeof multiple !== "boolean") || (!varied && multiple === true)) return null;
    const labels = new Set();
    const display = [];
    for (const option of options) {
      const title = option?.label, description = option?.description;
      if (!labelText(title, 100) || labels.has(title) || (multiple && title.includes(","))
        || (description !== undefined && !labelText(description, 240))) return null;
      labels.add(title);
      display.push({ label: title, ...(description === undefined ? {} : { description }) });
    }
    return { question, options: display, ...(varied ? { multiple, ...(freeText === true ? { freeText } : {}),
      ...(item.agent === "Codex" ? { agent: "Codex" } : {}) } : {}) };
  }

  function formResponses(raw) {
    if (!Array.isArray(raw) || raw.length < 2 || raw.length > 4) return null;
    const answers = [];
    for (const part of raw) {
      if (!part || typeof part !== "object" || Array.isArray(part) ||
        !Number.isInteger(part.mask) || part.mask < 0 || part.mask > 255 ||
        Object.keys(part).length !== (part.text === undefined ? 1 : 2) ||
        (part.text !== undefined && !labelText(part.text, 400)) || (part.mask === 0 && part.text === undefined)) return null;
      answers.push({ mask: part.mask, ...(part.text === undefined ? {} : { text: part.text }) });
    }
    return answers;
  }

  async function handleQuestion(req, device, route) {
    const { op, requestId, choice } = req;
    const approval = op === "readApprovals" || op === "answerReadApproval";
    const commandApproval = op === "commandApprovals" || op === "answerCommandApproval";
    const formList = op === "questionForms";
    const variedList = op === "questionsV2" || formList;
    const formAnswer = op === "answerQuestionForm";
    const multiAnswer = op === "answerMultiQuestion";
    const freeAnswer = op === "answerQuestionText";
    const answer = ["answerQuestion", "answerReadApproval", "answerCommandApproval"].includes(op) || multiAnswer || freeAnswer || formAnswer;
    if (!device) return failure("revoked");
    if (!device.allowed) return failure("denied");
    const present = () => {
      if (!route) return online(device);
      const visit = route.current(device);
      return route === relayHistory && visit?.interactive && visit.lease === req.decisionEpoch;
    };
    if (!present()) return failure(route ? "denied" : "offline");
    if (!requestQuestion) return failure("unavailable");
    const answers = formAnswer ? formResponses(req.answers) : null;
    const choiceLimit = approval || commandApproval ? 1 : multiAnswer || freeAnswer ? 255 : 7;
    if (Object.keys(req).length !== (freeAnswer ? 6 : answer ? 5 : 3) + (route ? 1 : 0)
      || (answer && (typeof requestId !== "string" || !/^[0-9a-f]{32}$/.test(requestId)))
      || (formAnswer && !answers)
      || (answer && !formAnswer && (!Number.isInteger(choice) || choice < (multiAnswer ? 1 : 0) || choice > choiceLimit))
      || (freeAnswer && !labelText(req.text, 400))) {
      return failure("invalid");
    }
    const command = { op, deviceId: device.id, ...(formAnswer ? { requestId, answers } : answer ? { requestId, choice } : {}),
      ...(route ? { decisionRoute: route.decisionRoute, decisionEpoch: req.decisionEpoch } : {}),
      ...(freeAnswer ? { text: req.text } : {}) };
    const listener = server;
    const controller = new AbortController();
    const expires = new Promise(resolve => controller.signal.addEventListener("abort", () => resolve(null), { once: true }));
    const deadline = setTimeout(() => controller.abort(), 2500);
    let response;
    try { response = await Promise.race([requestQuestion(command, controller.signal), expires]); }
    catch { response = null; }
    finally { clearTimeout(deadline); }
    const unchanged = listener === server && state.devices.includes(device) && device.allowed && present();
    if (answer) {
      if (response?.ok === false && response.error === "denied") return failure("denied");
      return { v: 1, ok: true, status: unchanged && response?.ok === true && response.status === "accepted"
        ? "accepted" : "unknown" };
    }
    if (!unchanged || response?.error === "denied") return failure("denied");
    if (response?.ok !== true || !Array.isArray(response.items) || response.items.length > 32) return failure("unavailable");
    const ids = new Set();
    const items = [];
    for (const item of response.items) {
      const { id, sessionId, path: relative, tool, prompts } = item ?? {};
      if (typeof id !== "string" || !/^[0-9a-f]{32}$/.test(id) || ids.has(id) || !secret(sessionId)) {
        return failure("unavailable");
      }
      ids.add(id);
      if (commandApproval) {
        if (tool !== "CodexCommand" || !labelText(item.command, 400) || item.command.includes("…")) return failure("unavailable");
        items.push({ id, sessionId, tool, command: item.command });
        continue;
      }
      if (approval) {
        if (tool !== "Read" || !labelText(relative, 240)
          || relative.split("/").some(part => !/^[\p{L}\p{N}][\p{L}\p{N} _.-]*$/u.test(part))) {
          return failure("unavailable");
        }
        items.push({ id, sessionId, tool: "Read", path: relative });
        continue;
      }
      if (prompts !== undefined) {
        if (!formList || !Array.isArray(prompts) || prompts.length < 2 || prompts.length > 4) return failure("unavailable");
        const prepared = prompts.map(value => questionDisplay(value, true));
        if (prepared.some(value => !value) || new Set(prepared.map(value => value.question)).size !== prepared.length) {
          return failure("unavailable");
        }
        items.push({ id, sessionId, prompts: prepared });
      } else {
        const prepared = questionDisplay(item, variedList);
        if (!prepared) return failure("unavailable");
        items.push({ id, sessionId, ...prepared });
      }
    }
    return { v: 1, ok: true, items };
  }

  function handle(req) {
    if (!req || typeof req !== "object" || Array.isArray(req)) return failure("invalid");
    if (req.v !== 1) return failure("version");
    const pair = req.op === "pair";
    if (!secret(req.key)) return failure("invalid");
    const hash = digest(req.key);
    const device = state.devices.find(d => d.hash === hash);
    if (["questions", "questionsV2", "questionForms", "answerQuestion", "answerMultiQuestion", "answerQuestionText", "answerQuestionForm",
      "readApprovals", "answerReadApproval", "commandApprovals", "answerCommandApproval"].includes(req.op)) {
      return handleQuestion(req, device);
    }
    if (["history", "send", "result"].includes(req.op)) return handleChat(req, device);
    if (Object.keys(req).length !== (pair ? 5 : 3)) return failure("invalid");
    if (req.op === "takeRelayProfile") return profileShare?.take(device) ?? failure("denied");
    if (req.op === "pet") return handlePet(device);
    if (req.op === "noticeState") return handleNoticeState(device);
    if (req.op === "decisionNoticeState") return handleDecisionNotice(device);
    if (req.op === "claudeNoticeState") return handleDecisionNotice(device, null, true);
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

  function relayRead(req, stateEpochs, historyRoute) {
    if (historyRoute && historyRoute !== relayHistory) return failure("denied");
    const chat = historyRoute?.readsEnabled && req && Object.hasOwn(req, "chatEpoch") && !Object.hasOwn(req, "activity") &&
      (req.op === "history" || (historyRoute.writesEnabled && ["send", "result"].includes(req.op)));
    const decisions = historyRoute?.decisionRoute;
    const decision = decisions && ["questionForms", "answerQuestion", "answerQuestionText", "answerQuestionForm",
      "commandApprovals", "answerCommandApproval"].includes(req?.op);
    const syncOperation = ["sync", "syncHistory", "syncInteractive"].includes(req?.op);
    const notice = stateEpochs && (req?.op === "noticeState" || decisions && req?.op === "decisionNoticeState");
    if (req?.v !== 1 || !secret(req.key) || (!chat && !decision && (Object.keys(req).length !== 3
      || !syncOperation && !notice))) {
      return failure("denied");
    }
    const hash = digest(req.key);
    const device = state.devices.find(d => d.hash === hash);
    if (!device) return failure("revoked");
    if (req.op === "noticeState") return handleNoticeState(device, stateEpochs);
    if (req.op === "decisionNoticeState") return handleDecisionNotice(device, historyRoute);
    if (decision) return handleQuestion(req, device, historyRoute);
    if (chat) return handleChat(req, device, historyRoute);
    let sessions = rowsFor(device);
    let decisionEpoch;
    // A single tunnel carries one request. Negotiate down to the desktop's scope in that response.
    if (historyRoute && (req.op === "syncHistory" || req.op === "syncInteractive")) {
      const interactive = Boolean(historyRoute.writesEnabled || decisions) && req.op === "syncInteractive";
      if (historyRoute.mark(device, interactive)) publish();
      const visit = historyRoute.current(device);
      if (decisions && interactive) decisionEpoch = visit?.lease;
      const grants = visit?.grants;
      sessions = sessions.map(row => {
        const grant = grants?.get(row.id);
        return grant ? { ...row, chat: grant.mode, chatEpoch: grant.epoch } : row;
      });
    }
    return { v: 1, ok: true, name, sessions, allowed: device.allowed, ...(decisionEpoch ? { decisionEpoch } : {}) };
  }

  function accept(socket, relayOwner = null, stateEpochs = null, historyRoute = null) {
    const buffer = Buffer.alloc(LIMIT);
    let length = 0;
    socket.on("error", () => socket.destroy());
    socket.on("data", async chunk => {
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
      try {
        if (relayOwner && relayOwner !== server) return socket.destroy();
        response = await (relayOwner ? relayRead(request, stateEpochs, historyRoute) : handle(request));
      } catch {
        response = request?.op === "send" ? { v: 1, ok: true, status: "unknown" } : failure("busy");
      }
      if (!relayOwner && request?.op === "pair" && !response.ok && invitation && --invitation.attempts === 0) {
        clearInvite();
        publish();
        response = failure("busy");
      }
      const line = JSON.stringify(response) + "\n";
      if (!socket.destroyed) socket.end(Buffer.byteLength(line) <= LIMIT ? line : JSON.stringify(failure("unavailable")) + "\n");
    });
  }

  function trackSocket(socket) {
    sockets.add(socket);
    const deadline = setTimeout(() => socket.destroy(), 10000);
    deadline.unref();
    socket.once("close", () => { clearTimeout(deadline); sockets.delete(socket); });
  }

  function createProfileShare(endpoint) {
    const { validPhoneRelay } = require("../../relay/desktop-config");
    const leases = new Map();
    let pending;
    function clear() {
      clearTimeout(pending?.timer);
      pending = null;
    }
    function expire() {
      if (pending && now() >= pending.until) clear();
    }
    return {
      status(id) {
        expire();
        if (!leases.has(id)) leases.set(id, random(16));
        return { profileLease: leases.get(id), profilePending: pending?.id === id };
      },
      offline(id) {
        leases.delete(id);
        if (pending?.id === id) clear();
      },
      share(id, lease, profile) {
        expire();
        const device = state.devices.find(d => d.id === id);
        if (profileShare !== this || pending || !online(device) || !lease || leases.get(id) !== lease ||
            !validPhoneRelay(profile) || profile.desktopPin !== pin || profile.host !== endpoint.hostname ||
            profile.port !== endpoint.port || profile.route !== endpoint.route || profile.fingerprint !== endpoint.fingerprint ||
            profile.dialSecret === endpoint.secret) throw Error("Relay share unavailable");
        pending = { id, lease, profile: { ...profile }, until: now() + 120000,
          timer: setTimeout(() => { clear(); publish(); }, 120000).unref() };
        publish();
      },
      cancel(id) {
        if (pending?.id === id) { clear(); publish(); }
      },
      take(device) {
        expire();
        if (!pending || !online(device) || pending.id !== device.id || pending.lease !== leases.get(device.id)) {
          return failure("denied");
        }
        const { profile } = pending;
        clear();
        publish();
        return { v: 1, ok: true, profile };
      },
      close: clear,
    };
  }

  function relayAcceptor(backgroundNotices = false, allowHistory = false, allowWrites = false, decisionRoute = null,
    endpoint = null) {
    const owner = server;
    if (!owner) throw new Error("LAN inactive");
    const stateEpochs = backgroundNotices === true ? new WeakMap() : null;
    profileShare?.close();
    const handoff = endpoint ? createProfileShare(endpoint) : null;
    profileShare = handoff;
    relayHistory?.close();
    const decisions = typeof decisionRoute === "string" && /^[a-f0-9]{32}$/.test(decisionRoute) ? decisionRoute : null;
    const historyRoute = allowHistory === true || decisions
      ? createRelayHistory(now, publish, allowHistory === true && allowWrites === true, allowHistory === true, decisions) : null;
    relayHistory = historyRoute;
    const inner = tls.createServer({ key: state.key, cert: state.cert, minVersion: "TLSv1.2", handshakeTimeout: 5000 },
      socket => accept(socket, owner, stateEpochs, historyRoute));
    const acceptTunnel = tunnel => {
      if (server !== owner || tunnel.destroyed || sockets.size >= 32) return false;
      trackSocket(tunnel);
      inner.emit("connection", tunnel);
      return true;
    };
    if (handoff) {
      acceptTunnel.shareProfile = (id, lease, profile) => handoff.share(id, lease, profile);
      acceptTunnel.cancelProfile = id => handoff.cancel(id);
    }
    acceptTunnel.close = () => {
      handoff?.close();
      if (profileShare === handoff) profileShare = null;
      historyRoute?.close();
      if (relayHistory === historyRoute) relayHistory = null;
    };
    return acceptTunnel;
  }

  async function close() {
    clearInvite();
    profileShare?.close();
    profileShare = null;
    petRequests.clear();
    noticeRequests.clear();
    decisionNoticeRequests.clear();
    claudeNoticeRequests.clear();
    noticeEpochs = new WeakMap();
    relayHistory?.close();
    relayHistory = null;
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
    const next = tls.createServer({ key: state.key, cert: state.cert, minVersion: "TLSv1.2", handshakeTimeout: 5000 },
      socket => accept(socket));
    next.maxConnections = 32;
    next.on("connection", trackSocket);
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
    invite, snapshot, shareReply, chat, relayAcceptor, shareRelayHistory,
    clearReply(id) {
      dropReply(id);
      return publish();
    },
    revoke: id => update(id),
    retrySave() {
      if (unsavedRevocation) save(state);
      return publish();
    },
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
      const changed = pruneChats();
      const routeChanged = relayHistory?.prune(state.devices, (device, id) => rowsFor(device).some(row => row.id === id));
      if (pruneReplies() || changed || routeChanged) publish();
    }
  };
}

module.exports = { createLan, privateIPv4 };
