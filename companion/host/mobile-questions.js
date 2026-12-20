"use strict";

const { randomBytes } = require("node:crypto");
const { createApprovalInbox } = require("./approval-inbox");
const { summaries } = require("./mobile");
const { explainRead } = require("./read-approval");

const id = value => typeof value === "string" && /^[a-f0-9]{32}$/.test(value);
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
const reject = () => ({ ok: false, error: "denied" });

function createMobileQuestions({ pending, isPermissionEntryLive, readSessions, readRuntime, recipient, reminder = () => null, onChange,
  approval = false, processIdentity }) {
  let inbox;
  const grants = new Map();
  const generations = new WeakMap();
  const kind = approval ? "approval" : "question";
  const tool = approval ? "Read" : "AskUserQuestion";
  const listOp = approval ? "readApprovals" : "questions";
  const answerOp = approval ? "answerReadApproval" : "answerQuestion";

  function targetOf(entry) {
    if (entry.agentId !== "claude-code" || entry.toolName !== tool || entry.profileId !== "local"
      || entry.host || entry.wslDistro || entry.subagentId || !uuid.test(entry.rawSessionId)) return null;
    const runtime = readRuntime(entry.sessionId);
    if (runtime?.agentId !== "claude-code" || runtime.rawSessionId !== entry.rawSessionId
      || (runtime.profileId ?? "local") !== "local" || runtime.host || runtime.wslDistro || runtime.headless
      || ["wsl", "webui"].includes(runtime.platform) || runtime.pidReachable === false
      || (approval && runtime.pidReachable !== true)
      || !Number.isInteger(runtime.agentPid) || runtime.agentPid <= 0) return null;
    const snapshot = readSessions();
    const rows = snapshot?.sessions?.filter(row => row.id === entry.sessionId) ?? [];
    if (rows.length !== 1 || rows[0].agentId !== "claude-code" || rows[0].rawSessionId !== entry.rawSessionId) return null;
    const [row] = summaries({ sessions: rows });
    if (!row) return null;
    let identity = runtime;
    if (processIdentity) {
      if (snapshot.sessions.some(other => other.id !== entry.sessionId && other.agentId === "claude-code" &&
          (other.rawSessionId === entry.rawSessionId || other.agentPid === runtime.agentPid))) return null;
      const start = processIdentity(runtime);
      if (!start) return null;
      identity = JSON.stringify([entry.sessionId, runtime.rawSessionId, runtime.cwd, runtime.platform,
        runtime.claudeConfigDir, runtime.transcriptPath, start]);
    }
    const generationKey = processIdentity ? entry : runtime;
    let generation = generations.get(generationKey);
    if (!generation) {
      generation = { identity, pid: runtime.agentPid, token: randomBytes(16).toString("hex") };
      generations.set(generationKey, generation);
    }
    if (generation.identity !== identity || generation.pid !== runtime.agentPid) return null;
    return row.id + ":" + generation.token;
  }

  function grantOf(device) {
    const local = grants.get(device);
    const current = local?.background ? reminder(device) : recipient(device);
    if (local?.claimed && current?.activity !== true) return null;
    return local && current?.lease === local.lease ? local.epoch : null;
  }

  function enable(value) {
    if (!value) {
      inbox?.close();
      inbox = undefined;
      grants.clear();
      return;
    }
    if (!inbox) {
      const versions = new WeakMap();
      inbox = createApprovalInbox({ pending, isPermissionEntryLive, targetOf, grantOf, onChange,
        describeApproval: approval ? entry => explainRead(entry, readRuntime(entry.sessionId), versions) : undefined });
    }
  }

  function clients() {
    return inbox ? [{ name: approval ? "clawd-companion-read" : "clawd-companion", client: inbox.client }] : [];
  }

  function reset() {
    if (!inbox) return;
    enable(false);
    enable(true);
  }

  function revoke(device, lease) {
    if (device === undefined) {
      for (const item of grants.keys()) revoke(item);
      return;
    }
    if (lease !== undefined && grants.get(device)?.lease !== lease) return;
    grants.delete(device);
    inbox?.invalidateDevice(device);
  }

  function revokeReminder(device) {
    const grant = grants.get(device);
    if (grant?.background || grant?.claimed) revoke(device);
  }

  const unshared = () => inbox?.localRequests(false) ?? [];
  const local = () => unshared().filter(item => item.kind === kind).map(({ id, target, question, detail, multiple, prompts }) => ({
    id, sessionCode: target.slice(0, 8), question: approval ? detail : prompts ? prompts[0].question : question,
    ...(multiple ? { multiple } : {}), ...(prompts ? { promptCount: prompts.length } : {}),
  }));

  async function share(requestId, deviceId, confirm, ownerStillCurrent) {
    const currentInbox = inbox;
    const device = reminder(deviceId) || recipient(deviceId);
    const request = unshared().find(value => value.id === requestId && value.kind === kind);
    if (!device || !request) return false;
    if (await confirm({ device, request }) !== true || inbox !== currentInbox || !ownerStillCurrent()
      || (device.background ? reminder(deviceId) : recipient(deviceId))?.lease !== device.lease) return false;
    const existingEpoch = grantOf(deviceId);
    if (existingEpoch && currentInbox.requestsFor(deviceId, existingEpoch).length) return false;
    grants.set(deviceId, { lease: device.lease, epoch: randomBytes(16).toString("hex"),
      ...(device.background ? { background: true, token: randomBytes(16).toString("hex") } : {}) });
    if (currentInbox.shareOnce(requestId, deviceId)) return true;
    grants.delete(deviceId);
    return false;
  }

  function notice(deviceId, lease) {
    const grant = grants.get(deviceId);
    if (!grant?.background || grant.lease !== lease || !grantOf(deviceId)) return null;
    return inbox?.requestsFor(deviceId, grant.epoch).length ? grant.token : null;
  }

  function request(input) {
    if (!id(input?.deviceId)) return reject();
    const { op, deviceId, requestId, choice } = input;
    const current = recipient(deviceId);
    if (!current) return reject();
    const epoch = grantOf(deviceId);
    const variedList = !approval && op === "questionsV2";
    const forms = !approval && op === "questionForms";
    if ((op === listOp || variedList || forms) && Object.keys(input).length === 2) {
      const items = (epoch ? inbox?.requestsFor(deviceId, epoch) ?? [] : []).filter(item => item.kind === kind &&
        (forms || (!item.prompts && (variedList || !item.multiple))));
      const grant = grants.get(deviceId);
      if (items.length && grant?.background) {
        // Only a compatible, foreground list request can claim the pending decision.
        const visit = recipient(deviceId);
        if (visit?.lease !== current.lease || visit.activity !== true || grantOf(deviceId) !== epoch) return reject();
        grants.set(deviceId, { lease: current.lease, epoch, claimed: true });
      }
      return { ok: true, items: items.map(item => {
        const idFields = { id: item.id, sessionId: item.target.split(":")[0] };
        if (approval) return { ...idFields, tool: "Read", path: item.detail };
        if (item.prompts) return { ...idFields, prompts: item.prompts.map(questionWire) };
        return { ...idFields, ...(forms || variedList ? questionWire(item) :
          { question: item.question, options: item.options }) };
      }) };
    }
    if (grants.get(deviceId)?.background) return reject();
    const formAnswer = !approval && op === "answerQuestionForm";
    if (formAnswer && Object.keys(input).length === 4 && id(requestId) && epoch
      && inbox?.decide(requestId, deviceId, epoch, { form: input.answers })) return { ok: true, status: "accepted" };
    const multiAnswer = !approval && op === "answerMultiQuestion";
    const freeAnswer = !approval && op === "answerQuestionText";
    if ((op === answerOp || multiAnswer || freeAnswer) && Object.keys(input).length === (freeAnswer ? 5 : 4) && id(requestId)
      && Number.isInteger(choice) && (!freeAnswer || typeof input.text === "string") && epoch
      && inbox?.decide(requestId, deviceId, epoch,
        approval ? ["allow", "deny"][choice] : freeAnswer ? { mask: choice, text: input.text }
          : multiAnswer ? { mask: choice } : choice)) {
      return { ok: true, status: "accepted" };
    }
    return reject();
  }

  return { enable, reset, clients, revoke, revokeReminder, local, share, request, notice, enabled: () => Boolean(inbox) };
}

function questionWire(item) {
  return { question: item.question, options: item.options, multiple: item.multiple === true,
    ...(item.freeText ? { freeText: true } : {}) };
}

// Keep a single opaque signal even if both kinds are pending. Removing one must not
// re-alert for the other, and a new approval must not be hidden behind a question.
function combinedNotice(entry, question, approval) {
  if (!question && !approval) {
    delete entry.notice;
    return null;
  }
  const previous = entry.notice;
  const added = (question && previous?.question !== question) || (approval && previous?.approval !== approval);
  const signal = added ? randomBytes(16).toString("hex") : previous.signal;
  entry.notice = { question, approval, signal };
  return signal;
}

module.exports = { createMobileQuestions, combinedNotice };
