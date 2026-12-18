"use strict";

const { spawn } = require("node:child_process");
const { randomBytes, createHash } = require("node:crypto");
const { createInterface } = require("node:readline");
const path = require("node:path");

const denied = { ok: false, error: "denied" };
const identifier = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
const text = (value, limit) => typeof value === "string" && value.length <= limit && value.length > 0 &&
  value === value.trim() && value.isWellFormed() && !/[\p{Cc}\p{Cf}]/u.test(value);
const inboxOps = new Set(["questions", "questionsV2", "questionForms", "commandApprovals"]);

function questionPrompt(question) {
  if (!text(question?.id, 80) || !/^[A-Za-z0-9_-]+$/.test(question.id) || !text(question.question, 390) ||
      (question.isSecret !== undefined && question.isSecret !== false) ||
      !Array.isArray(question.options) || question.options.length < 2 || question.options.length > 8) return null;
  const labels = new Set();
  const options = [];
  for (const option of question.options) {
    if (!text(option?.label, 100) || labels.has(option.label) ||
        (option.description && !text(option.description, 240))) return null;
    labels.add(option.label);
    options.push({ label: option.label, ...(option.description ? { description: option.description } : {}) });
  }
  return { key: question.id, question: question.question, options, freeText: question.isOther === true };
}

function questionView(input) {
  if (!Array.isArray(input) || input.length < 1 || input.length > 4) return null;
  const prompts = input.map(questionPrompt);
  if (prompts.some(prompt => !prompt) || new Set(prompts.map(prompt => prompt.key)).size !== prompts.length ||
      new Set(prompts.map(prompt => prompt.question)).size !== prompts.length) return null;
  return { kind: "question", ...prompts[0], prompts };
}

function commandView(input, owner) {
  const { command, cwd, kind, availableDecisions, networkApprovalContext } = input;
  if (!owner.allowCommands || kind !== "command" || networkApprovalContext != null || !text(command, 400) ||
      command.includes("…") || typeof cwd !== "string" || !path.isAbsolute(cwd) ||
      !Array.isArray(availableDecisions) || !availableDecisions.includes("accept")) return null;
  const canonical = value => process.platform === "win32" ? path.resolve(value).toLowerCase() : path.resolve(value);
  if (canonical(cwd) !== canonical(owner.cwd)) return null;
  const refuse = availableDecisions.includes("decline") ? "decline" : availableDecisions.includes("cancel") ? "cancel" : null;
  if (!refuse) return null;
  return { kind: "command", question: command, cwd, refuse, options: [{ label: "Allow once" }, { label: "Deny" }] };
}

function formSelections(answers) {
  if (!Array.isArray(answers) || answers.length < 2 || answers.length > 4) return null;
  const selections = [];
  for (const part of answers) {
    const mask = part?.mask;
    if (mask === 0 && typeof part.text === "string" && Object.keys(part).length === 2) {
      selections.push(part.text);
      continue;
    }
    if (!Number.isInteger(mask) || mask < 1 || mask > 128 || (mask & (mask - 1)) !== 0 ||
        Object.keys(part).length !== 1)
      return null;
    selections.push(Math.log2(mask));
  }
  return selections;
}

function createManagedCodex({ recipient, onChange = () => {}, launch = spawn, now = () => performance.now() }) {
  let run;
  let question;
  let failure = false;
  const notify = () => { try { onChange(); } catch { /* UI observers do not own a request. */ } };

  function clear() {
    if (!question) return;
    clearTimeout(question.timer);
    question = undefined;
    notify();
  }

  function retire(owner, failed) {
    if (owner !== run) return;
    run = undefined;
    failure = failed;
    clear();
    for (const slot of owner.pending.values()) {
      clearTimeout(slot.timer);
      slot.reject(Error("Codex connection ended"));
    }
    owner.pending.clear();
    owner.reader.close();
    owner.child.stdin.end();
    if (owner.child.exitCode === null) {
      const stop = setTimeout(() => owner.child.kill(), 1200).unref();
      owner.child.once("exit", () => clearTimeout(stop));
    }
    notify();
  }

  function write(owner, value) {
    if (run !== owner || !owner.child.stdin.writable) throw Error("Codex offline");
    owner.child.stdin.write(JSON.stringify(value) + "\n", error => { if (error) retire(owner, true); });
  }

  function rpc(owner, method, params) {
    const id = "clawd-" + ++owner.seq;
    const { resolve, reject, promise } = Promise.withResolvers();
    const timer = setTimeout(() => retire(owner, true), 15000).unref();
    owner.pending.set(id, { resolve, reject, timer });
    try { write(owner, { id, method, params }); }
    catch { retire(owner, true); }
    return promise;
  }

  function receive(owner, line) {
    if (owner !== run) return;
    let value;
    try {
      if (line.length > 262144) throw Error("Oversized Codex message");
      value = JSON.parse(line);
    } catch { retire(owner, true); return; }
    if (!value || typeof value !== "object" || Array.isArray(value)) return;
    const { id, method, params } = value;
    if (!method && owner.pending.has(id)) {
      const slot = owner.pending.get(id);
      owner.pending.delete(id);
      clearTimeout(slot.timer);
      if (value.error || !value.result) slot.reject(Error("Codex request failed"));
      else slot.resolve(value.result);
      return;
    }
    if (!identifier.test(owner.thread ?? "") || params?.threadId !== owner.thread) return;
    if (method === "turn/started" && owner.starting && identifier.test(params.turn?.id ?? "")) {
      owner.turn = params.turn.id;
      owner.starting = false;
      owner.seen.clear();
      return;
    }
    if (method === "turn/completed" && params.turn?.id === owner.turn) {
      owner.turn = null;
      clear();
      notify();
      return;
    }
    if (method === "item/completed" && owner.turn && params.turnId === owner.turn &&
        ["agentMessage", "plan"].includes(params.item?.type) && typeof params.item.text === "string") {
      owner.reply = params.item.text.replace(/[^\S\n]+/g, " ").trim().slice(0, 2000);
      notify();
      return;
    }
    if (method === "serverRequest/resolved" && question?.nativeId === params.requestId) { clear(); return; }
    if (!["item/tool/requestUserInput", "item/commandExecution/requestApproval"].includes(method) || !owner.turn || params.turnId !== owner.turn ||
        !(Number.isSafeInteger(id) || text(id, 128)) || owner.seen.size >= 32) return;
    if (owner.seen.has(id)) { retire(owner, true); return; }
    owner.seen.add(id);
    const view = method === "item/tool/requestUserInput" ? questionView(params.questions) : commandView(params, owner);
    if (!view || question) {
      owner.unsupported = true;
      notify();
      return;
    }
    const timer = setTimeout(clear, 60000).unref();
    question = { ...view, token: randomBytes(16).toString("hex"), nativeId: id, owner, turn: owner.turn,
      until: now() + 60000, timer };
    notify();
  }

  async function start({ executable, cwd, home, env = process.env, allowCommands = false }) {
    if (run || ![executable, cwd, home].every(p => typeof p === "string" && path.isAbsolute(p))) return false;
    failure = false;
    const child = launch(executable, ["app-server", "--stdio"], { cwd, env: { ...env, CODEX_HOME: home },
      windowsHide: true, stdio: ["pipe", "pipe", "pipe"] });
    const reader = createInterface({ input: child.stdout });
    const owner = { child, reader, seq: 0, pending: new Map(), seen: new Set(), cwd, opening: true,
      allowCommands: allowCommands === true };
    run = owner;
    child.stderr.resume();
    child.stdin.on("error", () => retire(owner, true));
    child.on("error", () => retire(owner, true));
    child.on("exit", () => retire(owner, true));
    reader.on("line", line => receive(owner, line));
    notify();
    try {
      await rpc(owner, "initialize", { clientInfo: { name: "clawd-mobile", version: "0.1.0" },
        capabilities: { experimentalApi: true } });
      write(owner, { method: "initialized" });
      const expectedPolicy = owner.allowCommands ? "on-request" : "never";
      const { thread, model, sandbox, approvalPolicy } = await rpc(owner, "thread/start", {
        cwd, sandbox: "read-only", approvalPolicy: expectedPolicy, ephemeral: true,
      });
      if (!identifier.test(thread?.id ?? "") || !text(model, 120) || sandbox?.type !== "readOnly" ||
          approvalPolicy !== expectedPolicy || run !== owner) throw Error("Unexpected Codex thread");
      owner.thread = thread.id;
      owner.model = model;
      owner.opening = false;
      notify();
      return true;
    } catch { retire(owner, true); return false; }
  }

  async function prompt(input) {
    const owner = run;
    if (!owner?.thread || owner.turn || owner.starting || !text(input, 4000)) return false;
    owner.starting = true;
    owner.unsupported = false;
    owner.reply = null;
    notify();
    try {
      const { turn } = await rpc(owner, "turn/start", { threadId: owner.thread, input: [{ type: "text", text: input }],
        collaborationMode: { mode: "plan", settings: { model: owner.model, developer_instructions: null, reasoning_effort: null } } });
      if (run !== owner || !identifier.test(turn?.id ?? "")) return false;
      if (owner.starting) { owner.turn = turn.id; owner.starting = false; owner.seen.clear(); }
      notify();
      return true;
    } catch { retire(owner, true); return false; }
  }

  function current(token) {
    return question && question.token === token && question.owner === run && run.turn === question.turn && now() < question.until ? question : null;
  }

  function wire(item, extended = false) {
    const base = { id: item.token, sessionId: createHash("sha256").update(item.owner.thread).digest("hex") };
    if (item.kind === "command") return { ...base, tool: "CodexCommand", command: item.question };
    const promptWire = prompt => ({ question: "Codex · " + prompt.question, options: prompt.options,
      ...(extended ? { multiple: false, agent: "Codex", ...(prompt.freeText ? { freeText: true } : {}) } : {}) });
    return item.prompts.length > 1 ? { ...base, prompts: item.prompts.map(promptWire) } : { ...base, ...promptWire(item) };
  }

  async function share(token, deviceId, confirm, ownerStillCurrent, kind = "question", relay = false) {
    const item = current(token);
    const device = recipient(deviceId, undefined, relay);
    if (!item || item.kind !== kind || item.device || !device) return false;
    const request = { kind, agent: "Codex", target: wire(item).sessionId, question: item.question, freeText: item.freeText,
      options: item.options, cwd: item.cwd,
      ...(item.prompts?.length > 1 ? { prompts: item.prompts.map(({ question, options, freeText }) => ({ question, options, freeText })) } : {}) };
    if (await confirm({ device, request }) !== true || current(token) !== item || item.device || !ownerStillCurrent() ||
        recipient(deviceId, device.lease, relay)?.lease !== device.lease) return false;
    item.device = { id: deviceId, lease: device.lease, relay, notice: device.background ? randomBytes(16).toString("hex") : null };
    notify();
    return true;
  }

  function answerResult(item, choice) {
    if (item.kind === "command") {
      return choice === 0 || choice === 1 ? { decision: choice === 0 ? "accept" : item.refuse } : null;
    }
    const indices = item.prompts.length === 1 ? [choice] : choice;
    if (!Array.isArray(indices) || indices.length !== item.prompts.length) return null;
    const pairs = item.prompts.map(({ key, options, freeText }, i) => {
      const choice = indices[i];
      const label = Number.isInteger(choice) ? options[choice]?.label :
        freeText && text(choice, 400) && !options.some(option => option.label === choice) ? choice : null;
      return label ? [key, { answers: [label] }] : null;
    });
    return pairs.every(Boolean) ? { answers: Object.fromEntries(pairs) } : null;
  }

  function decide(item, choice) {
    if (!item || current(item.token) !== item) return false;
    const result = answerResult(item, choice);
    if (!result) return false;
    clear();
    try {
      write(item.owner, { id: item.nativeId, result });
      return true;
    } catch { return false; }
  }

  function revoke(deviceId, lease) {
    if (!question?.device || deviceId !== undefined && question.device.id !== deviceId ||
        lease !== undefined && question.device.lease !== lease) return;
    // A revoked share never becomes shareable again under the old request ticket.
    question.device = undefined;
    question.token = randomBytes(16).toString("hex");
    notify();
  }

  function request(input, relay = false) {
    const item = question && current(question.token);
    if (!item?.device || item.device.relay !== relay || input.deviceId !== item.device.id ||
        recipient(input.deviceId, item.device.lease, relay)?.lease !== item.device.lease) return null;
    const command = item.kind === "command";
    const grouped = item.prompts?.length > 1;
    if (inboxOps.has(input.op) && (input.op === "commandApprovals") === command && Object.keys(input).length === 2)
      return grouped && input.op !== "questionForms" ? null : wire(item, input.op !== "questions");
    if (!command && !grouped && input.op === "answerQuestionText" && input.requestId === item.token) {
      return input.choice === 0 && typeof input.text === "string" && Object.keys(input).length === 5 && decide(item, input.text)
        ? { ok: true, status: "accepted" } : denied;
    }
    const op = command ? "answerCommandApproval" : grouped ? "answerQuestionForm" : "answerQuestion";
    if (input.op !== op || input.requestId !== item.token) return null;
    const answer = grouped ? formSelections(input.answers) : input.choice;
    return Object.keys(input).length === 4 && decide(item, answer) ? { ok: true, status: "accepted" } : denied;
  }

  const local = () => question && current(question.token);
  return { start, prompt, share, revoke, request, stop: () => { if (run) retire(run, false); },
    owns: token => current(token)?.kind === "question", answer: (token, index) => decide(current(token), index),
    notice(id, lease) {
      const item = local();
      return item?.device && item.device.id === id && item.device.lease === lease ? item.device.notice : null;
    },
    snapshot() {
      const item = local();
      return { state: run ? (run.opening ? "opening" : run.turn || run.starting ? "busy" : "ready") : failure ? "failed" : "stopped",
        allowCommands: run?.allowCommands === true, unsupported: run?.unsupported === true, reply: run?.reply ?? null,
        question: item ? { id: item.token, kind: item.kind, question: item.question,
          options: item.options, freeText: item.freeText === true, shared: Boolean(item.device), ...(item.prompts?.length > 1 ? {
            prompts: item.prompts.map(({ question, options, freeText }) => ({ question, options, freeText })),
          } : {}) } : null };
    } };
}

module.exports = { createManagedCodex };
