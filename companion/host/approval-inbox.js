"use strict";

const { randomBytes } = require("node:crypto");
const { createApprovalBinder } = require("./approval-binding");

const idPattern = /^[a-f0-9]{32}$/;
const targetPattern = /^[a-zA-Z0-9_.:-]{1,128}$/;
const validId = value => typeof value === "string" && idPattern.test(value);
const safe = (value, limit) => typeof value === "string" && value.length > 0 && value.length <= limit
  && value === value.trim() && value.isWellFormed() && !/[\p{Cc}\p{Cf}]/u.test(value);

function supportedQuestion(entry) {
  if (entry.agentId !== "claude-code" || entry.toolName !== "AskUserQuestion") return null;
  const questions = (entry.elicitationWireInput || entry.toolInput)?.questions;
  if (!Array.isArray(questions) || questions.length < 1 || questions.length > 4) return null;
  const prompts = questions.map(questionView);
  if (prompts.some(prompt => !prompt) || new Set(prompts.map(prompt => prompt.question)).size !== prompts.length) return null;
  return prompts.length === 1 ? prompts[0] : Object.freeze({ prompts: Object.freeze(prompts) });
}

function questionView(question) {
  if (!safe(question?.question, 400) || Object.hasOwn(Object.prototype, question.question)
    || (question.multiSelect !== undefined && typeof question.multiSelect !== "boolean")
    || !Array.isArray(question.options) || question.options.length < 2 || question.options.length > 8) return null;
  const options = [];
  const labels = new Set();
  for (const option of question.options) {
    const { label, description } = option ?? {};
    if (!safe(label, 100) || labels.has(label) || (question.multiSelect && label.includes(","))
      || (description && !safe(description, 240))) return null;
    labels.add(label);
    options.push(Object.freeze({ label, ...(description ? { description } : {}) }));
  }
  return Object.freeze({ question: question.question, options: Object.freeze(options),
    ...(question.multiSelect ? { multiple: true } : {}),
    ...(question.allowOther === undefined || question.allowOther === true ? { freeText: true } : {}) });
}

function answerQuestion(view, choice) {
  const { multiple, options, freeText } = view;
  if (!multiple && Number.isInteger(choice) && choice >= 0 && choice < options.length) return options[choice].label;
  const mask = choice?.mask;
  const text = choice?.text;
  if (!Number.isInteger(mask) || mask < 0 || mask >= (1 << options.length)) return null;
  const labels = options.filter((_option, index) => (mask & (1 << index)) !== 0).map(option => option.label);
  if (text === undefined) return multiple && labels.length ? labels.join(", ") : null;
  if (!freeText || !safe(text, 400) || (!multiple && mask !== 0)
    || (multiple && text.includes(",")) || options.some(option => option.label === text)) return null;
  return [...labels, text].join(", ");
}

function answerForm(prompts, entered) {
  if (!Array.isArray(entered) || entered.length !== prompts.length) return null;
  const values = prompts.map((prompt, index) => {
    const part = entered[index];
    if (!part || typeof part !== "object" || Array.isArray(part) ||
      Object.keys(part).length !== (part.text === undefined ? 1 : 2) ||
      !Number.isInteger(part.mask) || part.mask < 0 || part.mask >= (1 << prompt.options.length)) return null;
    if (part.text !== undefined || prompt.multiple) return answerQuestion(prompt, part);
    if (part.mask === 0 || (part.mask & (part.mask - 1)) !== 0) return null;
    return answerQuestion(prompt, Math.log2(part.mask));
  });
  return values.some(value => value === null) ? null : Object.fromEntries(values.map((value, index) => [index, value]));
}

// These dependencies belong to the desktop host. A renderer or phone cannot
// supply the source identity, grant epoch, supported operation view, or clock.
function createApprovalInbox({ pending, isPermissionEntryLive, targetOf, grantOf,
  describeApproval = () => null, now = () => performance.now(), ttl = 60_000, onChange = () => {} }) {
  if (![pending, isPermissionEntryLive, targetOf, grantOf, describeApproval, now, onChange].every(fn => typeof fn === "function")
    || !Number.isSafeInteger(ttl) || ttl < 1 || ttl > 60_000) throw new TypeError("Invalid approval inbox dependencies");

  const records = new Map();
  let closed = false;
  const client = Object.freeze({
    requestApproval: (_payload, options) => capture("approval", options?.signal),
    requestElicitation: (_payload, options) => capture("question", options?.signal),
  });
  const bind = createApprovalBinder({ client, pending, isPermissionEntryLive });

  function changed() {
    try { onChange(); } catch { /* Observer does not own a decision. */ }
  }

  function finish(record, decision = null) {
    if (records.get(record.id) !== record) return false;
    records.delete(record.id);
    clearTimeout(record.timer);
    record.signal.removeEventListener("abort", record.abort);
    record.binding.invalidate();
    record.resolve(decision);
    changed();
    return true;
  }

  function currentView(kind, entry) {
    if (kind === "question") return supportedQuestion(entry);
    const view = describeApproval(entry);
    if (!safe(view?.tool, 80) || !safe(view?.detail, 400)) return null;
    return Object.freeze({ tool: view.tool, detail: view.detail });
  }

  async function capture(kind, signal) {
    if (closed || records.size >= 32) return null;
    const deadline = now() + ttl;
    const binding = await bind(signal);
    if (!binding) return null;
    let retained = false;
    try {
      const matches = pending().filter(entry => binding.matches(entry));
      if (matches.length !== 1) return null;
      const [entry] = matches;
      if (entry.remoteOnly === true) return null;
      const target = targetOf(entry);
      const view = currentView(kind, entry);
      const remaining = deadline - now();
      if (!view || typeof target !== "string" || !targetPattern.test(target) || !Number.isFinite(remaining)
        || remaining <= 0 || closed || records.size >= 32 || !binding.matches(entry)) return null;
      const result = Promise.withResolvers();
      const id = randomBytes(16).toString("hex");
      const record = { id, kind, entry, target, view, viewKey: JSON.stringify(view), deadline, signal, binding,
        resolve: result.resolve, share: null, abort: null, timer: null };
      record.abort = () => finish(record);
      record.timer = setTimeout(record.abort, Math.ceil(remaining));
      record.timer.unref();
      records.set(id, record);
      signal.addEventListener("abort", record.abort, { once: true });
      retained = true;
      if (signal.aborted) finish(record);
      else changed();
      return result.promise;
    } catch { return null; }
    finally { if (!retained) binding.invalidate(); }
  }

  function live(record) {
    if (!record || records.get(record.id) !== record) return false;
    try {
      if (now() < record.deadline && record.entry.remoteOnly !== true && record.binding.matches(record.entry)
        && targetOf(record.entry) === record.target && JSON.stringify(currentView(record.kind, record.entry)) === record.viewKey
        && record.binding.matches(record.entry) && now() < record.deadline && records.get(record.id) === record) return true;
    } catch { /* No live target. */ }
    finish(record);
    return false;
  }

  function grant(device) {
    if (!validId(device)) return null;
    try {
      const value = grantOf(device);
      return validId(value) ? value : null;
    } catch { return null; }
  }

  function localRequests(includeShared = true) {
    return [...records.values()].filter(record => live(record) && (includeShared || !record.share))
      .map(({ id, kind, target, view }) => ({ id, kind, target, ...view }));
  }

  function shareOnce(id, device) {
    if (!validId(id)) return false;
    const record = records.get(id);
    const epoch = grant(device);
    if (!epoch || !live(record) || record.share) return false;
    record.share = { device, epoch };
    changed();
    return true;
  }

  function shared(record, device, epoch) {
    if (!record?.share || record.share.device !== device || record.share.epoch !== epoch) return false;
    if (!live(record)) return false;
    if (grant(device) !== epoch) {
      finish(record);
      return false;
    }
    return records.get(record.id) === record;
  }

  function requestsFor(device, epoch) {
    return [...records.values()].filter(record => shared(record, device, epoch))
      .map(({ id, kind, target, view }) => ({ id, kind, target, ...view }));
  }

  function decide(id, device, epoch, choice) {
    if (!validId(id)) return false;
    const record = records.get(id);
    if (!shared(record, device, epoch)) return false;
    let decision;
    if (record.kind === "approval" && (choice === "allow" || choice === "deny")) decision = choice;
    if (record.kind === "question") {
      if (record.view.prompts) {
        const answers = answerForm(record.view.prompts, choice?.form);
        if (answers) decision = { type: "elicitation-submit", answers };
      } else {
        const value = answerQuestion(record.view, choice);
        if (value !== null) decision = { type: "elicitation-submit", answers: { 0: value } };
      }
    }
    if (decision === undefined || !shared(record, device, epoch)) return false;
    return finish(record, decision);
  }

  function invalidateDevice(device) {
    for (const record of records.values()) if (record.share?.device === device) finish(record);
  }

  function close() {
    closed = true;
    for (const record of records.values()) finish(record);
  }

  return Object.freeze({ client, localRequests, shareOnce, requestsFor, decide, invalidateDevice, close });
}

module.exports = { createApprovalInbox };
