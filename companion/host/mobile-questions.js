"use strict";

const { randomBytes } = require("node:crypto");
const { createApprovalInbox } = require("./approval-inbox");
const { summaries } = require("./mobile");
const { explainRead } = require("./read-approval");

const id = value => typeof value === "string" && /^[a-f0-9]{32}$/.test(value);
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;
const reject = () => ({ ok: false, error: "denied" });

function createMobileQuestions({ pending, isPermissionEntryLive, readSessions, readRuntime, recipient, onChange,
  approval = false }) {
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
    let generation = generations.get(runtime);
    if (!generation || generation.pid !== runtime.agentPid) {
      generation = { pid: runtime.agentPid, token: randomBytes(16).toString("hex") };
      generations.set(runtime, generation);
    }
    return row.id + ":" + generation.token;
  }

  function grantOf(device) {
    const local = grants.get(device);
    const current = recipient(device);
    return local && current?.lease === local.lease ? local.epoch : null;
  }

  function enable(value) {
    if (!value) {
      inbox?.close();
      inbox = undefined;
      grants.clear();
      return;
    }
    if (!inbox) inbox = createApprovalInbox({ pending, isPermissionEntryLive, targetOf, grantOf, onChange,
      describeApproval: approval ? entry => explainRead(entry, readRuntime(entry.sessionId)) : undefined });
  }

  function clients() {
    return inbox ? [{ name: approval ? "clawd-companion-read" : "clawd-companion", client: inbox.client }] : [];
  }

  function reset() {
    if (!inbox) return;
    enable(false);
    enable(true);
  }

  function revoke(device) {
    if (device === undefined) {
      for (const item of grants.keys()) revoke(item);
      return;
    }
    grants.delete(device);
    inbox?.invalidateDevice(device);
  }

  const unshared = () => inbox?.localRequests(false) ?? [];
  const local = () => unshared().filter(item => item.kind === kind).map(({ id, target, question, detail, multiple }) => ({
    id, sessionCode: target.slice(0, 8), question: approval ? detail : question, ...(multiple ? { multiple } : {}),
  }));

  async function share(requestId, deviceId, confirm, ownerStillCurrent) {
    const currentInbox = inbox;
    const device = recipient(deviceId);
    const request = unshared().find(value => value.id === requestId && value.kind === kind);
    if (!device || !request) return false;
    if (await confirm({ device, request }) !== true || inbox !== currentInbox || !ownerStillCurrent()
      || recipient(deviceId)?.lease !== device.lease) return false;
    const existingEpoch = grantOf(deviceId);
    if (existingEpoch && currentInbox.requestsFor(deviceId, existingEpoch).length) return false;
    if (!existingEpoch) grants.set(deviceId, { lease: device.lease, epoch: randomBytes(16).toString("hex") });
    if (currentInbox.shareOnce(requestId, deviceId)) return true;
    if (!existingEpoch) grants.delete(deviceId);
    return false;
  }

  function request(input) {
    if (!id(input?.deviceId)) return reject();
    const { op, deviceId, requestId, choice } = input;
    const current = recipient(deviceId);
    if (!current) return reject();
    const epoch = grantOf(deviceId);
    const variedList = !approval && op === "questionsV2";
    if ((op === listOp || variedList) && Object.keys(input).length === 2) {
      const items = epoch ? inbox?.requestsFor(deviceId, epoch) ?? [] : [];
      return { ok: true, items: items.filter(item => item.kind === kind && (variedList || !item.multiple)).map(item => ({
        id: item.id, sessionId: item.target.split(":")[0],
        ...(approval ? { tool: "Read", path: item.detail } : { question: item.question, options: item.options,
          ...(variedList ? { multiple: item.multiple === true, ...(item.freeText ? { freeText: true } : {}) } : {}) }),
      })) };
    }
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

  return { enable, reset, clients, revoke, local, share, request, enabled: () => Boolean(inbox) };
}

module.exports = { createMobileQuestions };
