"use strict";

const assert = require("node:assert/strict");
const test = require("node:test");
const { execFileSync } = require("node:child_process");
const { EventEmitter } = require("node:events");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const { createApprovalBinder } = require("../host/approval-binding");
const { createApprovalInbox } = require("../host/approval-inbox");
const { createMobileQuestions, combinedNotice } = require("../host/mobile-questions");

test("overlapping Claude shares rotate one anonymous signal only on additions", () => {
  const phone = {};
  assert.equal(combinedNotice(phone, null, null), null);
  const first = combinedNotice(phone, "question", null);
  assert.match(first, /^[0-9a-f]{32}$/);
  assert.equal(combinedNotice(phone, "question", null), first);
  const next = combinedNotice(phone, "question", "approval");
  assert.match(next, /^[0-9a-f]{32}$/);
  assert.notEqual(first, next);
  assert.equal(combinedNotice(phone, "question", "approval"), next);
  assert.equal(combinedNotice(phone, null, "approval"), next);
  assert.notEqual(combinedNotice({}, null, "approval"), next);
  const third = combinedNotice(phone, "new question", "approval");
  assert.notEqual(third, next);
  assert.equal(combinedNotice(phone, "new question", null), third);
  assert.equal(combinedNotice(phone, null, null), null);
});

// Load only the pinned permission logic. No working-tree sources, real
// Electron, settings, hooks, filesystem adapters, network or CLI processes.
const sha = "bb0f7767121baea962322d232a3181195fe49d43";
const modules = {
  "./shortcut-actions": { getDefaultShortcuts: () => ({}) },
  "./permission-reminder": { reminderHolds: () => false },
  "./permission-review": { isPermissionReviewEnabled: () => false },
  "./permission-review-command": { reviewStampAllows: () => false },
  "./i18n": { createTranslator: () => key => key },
  "../agents/opencode-family": { isOpencodeFamily: () => false, isOpencodeFamilyEntry: () => false },
  "../hooks/server-config": { CLAWD_SERVER_HEADER: "x-test", CLAWD_SERVER_ID: "fake" },
  path: require("node:path"),
};
function load(name) {
  const source = execFileSync("git", ["show", sha + ":src/" + name + ".js"], {
    cwd: __dirname, encoding: "utf8", maxBuffer: 1024 * 1024,
  });
  const module = { exports: {} };
  vm.runInNewContext(source, {
    module, exports: module.exports, require: id => modules[id] ?? {},
    process: { platform: "win32" }, AbortController, setTimeout, clearTimeout,
    Buffer, URL, setImmediate, clearImmediate,
  }, { filename: sha + "/src/" + name + ".js" });
  modules["./" + name] = module.exports;
  return module.exports;
}
load("passive-notify-entry");
load("secret-redact");
load("text-scale");
load("permission-overflow-model");
load("bubble-format");
const { classifyPermissionInteraction } = load("permission-automation-policy");
const initPermission = load("permission");

function harness(probe, keepCaptureClient = true) {
  const calls = [];
  const sessions = new Map();
  const others = [];
  function capture(kind, payload, { signal }) {
    const result = Promise.withResolvers();
    const registered = api.pendingPermissions.some(p => p.remoteApprovalRequests?.some(r => r.signal === signal));
    calls.push({ kind, payload, signal, registered, binding: bind(signal), resolve: result.resolve });
    return result.promise;
  }
  const client = {
    requestApproval: (...args) => capture("approval", ...args),
    requestElicitation: (...args) => capture("question", ...args),
  };
  const api = initPermission({
    sessions, lang: "en", win: { isDestroyed: () => false },
    getRemoteApprovalClients: () => keepCaptureClient ? [{ name: "test", client }, ...others] : others,
    getBubblePolicy: () => ({ enabled: false, autoCloseMs: 0 }),
    getPetWindowBounds: () => ({ x: 0, y: 0, width: 100, height: 100 }),
    getNearestWorkArea: () => ({ x: 0, y: 0, width: 1200, height: 800 }),
    getHitRectScreen: () => null, getHudReservedOffset: () => 0,
    repositionUpdateBubble() {}, subscribeShortcuts: () => () => {},
  });
  const deps = { client, pending: () => api.pendingPermissions, isPermissionEntryLive: entry => {
    const live = api.isPermissionEntryLive(entry);
    probe?.(entry);
    return live;
  } };
  const bind = createApprovalBinder(deps);
  function start(sessionId, question = false, read = null) {
    const agentId = "claude-code";
    const toolName = question ? "AskUserQuestion" : read ? "Read" : "Bash";
    const toolInput = question ? { questions: [{ question: "same question", options: [{ label: "A" }, { label: "B" }] }] }
      : read ?? { description: "same description" };
    const replies = [];
    const res = Object.assign(new EventEmitter(), {
      writeHead() { this.headersSent = true; },
      end(body) { replies.push(body); this.writableEnded = true; this.emit("finish"); },
    });
    sessions.set(sessionId, { cwd: "/isolated/" + sessionId + "/same-project" });
    const entry = {
      sessionId, rawSessionId: sessionId, profileId: "local", agentId, toolName, toolInput, res,
      interaction: classifyPermissionInteraction({ agentId, toolName }),
      createdAt: Date.now(), suggestions: [], isElicitation: question,
    };
    api.addPendingPermission(entry);
    assert.equal(api.maybeStartRemoteApproval(entry), true);
    return { entry, replies, ...calls.at(-1) };
  }
  return { api, start, bind, deps, others };
}

function inboxHarness(t) {
  const h = harness(undefined, false);
  const a = "a".repeat(32);
  const b = "b".repeat(32);
  const epochA = "1".repeat(32);
  const epochB = "2".repeat(32);
  const grants = new Map([[a, epochA], [b, epochB]]);
  const targetOverrides = new Map();
  let now = 100;
  const inbox = createApprovalInbox({ pending: () => h.api.pendingPermissions,
    isPermissionEntryLive: entry => h.api.isPermissionEntryLive(entry),
    targetOf: entry => targetOverrides.get(entry) ?? `isolated:${entry.sessionId}:generation-1`,
    grantOf: id => grants.get(id),
    describeApproval: () => ({ tool: "FixtureTool", detail: "Synthetic operation only" }), now: () => now });
  h.others.push({ name: "companion-fixture", client: inbox.client });
  t.after(inbox.close);
  return { ...h, inbox, a, b, epochA, epochB, grants, targetOverrides, advance: ms => { now += ms; } };
}

const turn = () => new Promise(resolve => setImmediate(resolve));
const upstreamDecision = entry => JSON.parse(entry.replies[0]).hookSpecificOutput.decision;

test("Claude reminder grants disclose no question until the intended direct foreground visit", async t => {
  const h = harness();
  const phone = "a".repeat(32), other = "b".repeat(32);
  const id = "00000000-0000-0000-0000-000000000055";
  const row = { id, rawSessionId: id, agentId: "claude-code", cwd: "/fixture/same" };
  const runtime = { ...row, agentPid: 123, pidReachable: true };
  let direct;
  const background = { lease: Symbol(), background: true };
  const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: [row] }),
    readRuntime: () => runtime, recipient: dev => dev === phone ? direct : { lease: Symbol() },
    reminder: dev => dev === phone ? background : null });
  t.after(() => mobile.enable(false));
  mobile.enable(true);
  h.others.push(...mobile.clients());
  const original = h.start(id, true);
  await turn();
  const [item] = mobile.local();
  assert.ok(await mobile.share(item.id, phone, async ({ device }) => device.background, () => true));
  const token = mobile.notice(phone, background.lease);
  assert.match(token, /^[a-f0-9]{32}$/);
  assert.notEqual(token, item.id);
  assert.equal(mobile.notice(phone, Symbol()), null);
  assert.equal(mobile.notice(other, background.lease), null);
  const list = deviceId => mobile.request({ op: "questions", deviceId });
  const answer = deviceId => mobile.request({ op: "answerQuestion", deviceId, requestId: item.id, choice: 1 });
  assert.equal(list(phone).ok, false);
  assert.equal(answer(phone).ok, false);
  direct = { lease: Symbol(), activity: true };
  assert.equal(answer(phone).ok, false);
  assert.deepEqual(list(other).items, []);
  assert.equal(list(phone).items.length, 1);
  assert.equal(mobile.notice(phone, background.lease), null);
  assert.equal(answer(other).ok, false);
  direct = { lease: Symbol() };
  assert.equal(answer(phone).ok, false);
  assert.deepEqual(list(phone).items, []);
  assert.equal(original.replies.length, 0);
});

test("Claude reminder grant is claimed by the same foreground visit before answering", async t => {
  const h = harness();
  const phone = "a".repeat(32);
  const id = "00000000-0000-0000-0000-000000000056";
  const row = { id, rawSessionId: id, agentId: "claude-code", cwd: "/fixture/same" };
  const runtime = { ...row, agentPid: 123, pidReachable: true };
  const background = { lease: Symbol(), background: true };
  const foreground = { lease: Symbol(), activity: true };
  const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: [row] }),
    readRuntime: () => runtime, recipient: () => foreground, reminder: () => background });
  t.after(() => mobile.enable(false));
  mobile.enable(true);
  h.others.push(...mobile.clients());
  const original = h.start(id, true);
  await turn();
  const [item] = mobile.local();
  assert.ok(await mobile.share(item.id, phone, async ({ device }) => device.background, () => true));
  assert.equal(mobile.request({ op: "questions", deviceId: phone }).items.length, 1);
  assert.equal(mobile.request({ op: "answerQuestion", deviceId: phone, requestId: item.id, choice: 1 }).status, "accepted");
  await turn();
  assert.equal(original.replies.length, 1);
  const resolved = JSON.parse(original.replies[0]);
  assert.equal(resolved.hookSpecificOutput.decision.behavior, "allow");
  assert.equal(resolved.hookSpecificOutput.decision.updatedInput.answers["same question"], "B");
});

test("withdrawing activity after a foreground claim cannot revive a Claude reminder", async t => {
  const h = harness();
  const phone = "a".repeat(32);
  const id = "00000000-0000-0000-0000-000000000087";
  const row = { id, rawSessionId: id, agentId: "claude-code", cwd: "/fixture" };
  const runtime = { ...row, agentPid: 123, pidReachable: true };
  const background = { lease: Symbol(), background: true };
  const direct = { lease: Symbol(), activity: true };
  const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: [row] }),
    readRuntime: () => runtime, recipient: () => direct, reminder: () => background });
  t.after(() => mobile.enable(false));
  mobile.enable(true);
  h.others.push(...mobile.clients());
  const original = h.start(id, true);
  await turn();
  const [item] = mobile.local();
  assert.ok(await mobile.share(item.id, phone, async () => true, () => true));
  const list = () => mobile.request({ op: "questions", deviceId: phone });
  assert.equal(list().items.length, 1);
  mobile.revoke(phone, background.lease);
  assert.equal(list().items.length, 1);
  direct.activity = false;
  mobile.revokeReminder(phone);
  direct.activity = true;
  assert.deepEqual(list().items, []);
  assert.equal(mobile.request({ op: "answerQuestion", deviceId: phone, requestId: item.id, choice: 0 }).ok, false);
  assert.equal(original.replies.length, 0);
});

test("desktop explicitly shares one live local single-choice question with one paired phone", async t => {
  const h = harness();
  const a = "a".repeat(32), b = "b".repeat(32);
  const first = "00000000-0000-0000-0000-000000000001";
  const second = "00000000-0000-0000-0000-000000000002";
  const devices = new Map([[a, { lease: Symbol() }], [b, { lease: Symbol() }]]);
  const rows = [first, second].map(id => ({ id, rawSessionId: id, agentId: "claude-code", cwd: "/fixture/same" }));
  const sessions = new Map(rows.map(row => [row.id, { ...row, agentPid: 123, pidReachable: true }]));
  const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: rows }),
    readRuntime: id => sessions.get(id), recipient: id => devices.get(id) });
  t.after(() => mobile.enable(false));
  const list = deviceId => mobile.request({ op: "questions", deviceId }).items;
  assert.deepEqual(mobile.clients(), []);
  assert.deepEqual(list(a), []);
  mobile.enable(true);
  h.others.push(...mobile.clients());
  const original = h.start(first, true);
  const sameTitle = h.start(second, true);
  await turn();
  const [left, right] = mobile.local();
  assert.equal(left.question, right.question);
  assert.notEqual(left.sessionCode, right.sessionCode);
  assert.deepEqual(list(a), []);
  assert.equal(await mobile.share(left.id, a, async () => false, () => true), false);
  assert.equal(await mobile.share(left.id, a, async () => {
    devices.set(a, { lease: Symbol() });
    return true;
  }, () => true), false);
  assert.equal(await mobile.share(left.id, b, async () => true, () => true), true);
  assert.equal(await mobile.share(right.id, b, async () => true, () => true), false);
  assert.deepEqual(list(a), []);
  assert.deepEqual(list(b).map(item => item.id), [left.id]);
  const answer = (deviceId, requestId, choice = 1) =>
    mobile.request({ op: "answerQuestion", deviceId, requestId, choice });
  assert.equal(answer(a, left.id).ok, false);
  assert.equal(answer(b, left.id, 2).ok, false);
  assert.deepEqual(answer(b, left.id), { ok: true, status: "accepted" });
  assert.equal(answer(b, left.id).ok, false);
  await turn();
  assert.equal(upstreamDecision(original).updatedInput.answers["same question"], "B");
  assert.equal(sameTitle.replies.length, 0);
  assert.equal(await mobile.share(right.id, b, async () => true, () => true), true);
  mobile.revoke(b);
  assert.equal(answer(b, right.id).ok, false);
  assert.deepEqual(list(b), []);
  assert.equal(sameTitle.replies.length, 0);
});

test("multi-select hides from old phones and resolves only a nonempty subset by original order", async t => {
  const h = harness();
  const id = "00000000-0000-0000-0000-000000000021";
  const phone = "a".repeat(32);
  const lease = Symbol();
  const row = { id, rawSessionId: id, agentId: "claude-code", cwd: "/fixture/project" };
  const runtime = { ...row, agentPid: 10 };
  const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: [row] }),
    readRuntime: () => runtime, recipient: () => ({ lease }) });
  mobile.enable(true);
  t.after(() => mobile.enable(false));
  h.others.push(...mobile.clients());
  const candidate = h.start(id, true);
  candidate.entry.toolInput.questions[0].multiSelect = true;
  candidate.entry.toolInput.questions[0].options.push({ label: "C" });
  await turn();
  const [card] = mobile.local();
  assert.equal(card.multiple, true);
  assert.equal(await mobile.share(card.id, phone, async () => true, () => true), true);
  const list = op => mobile.request({ op, deviceId: phone });
  const answer = (op, choice) => mobile.request({ op, deviceId: phone, requestId: card.id, choice });
  assert.deepEqual(list("questions").items, []);
  assert.equal(list("questionsV2").items[0].multiple, true);
  assert.equal(answer("answerQuestion", 0).ok, false);
  for (const invalid of [0, 8, 1.25, "5", -1]) assert.equal(answer("answerMultiQuestion", invalid).ok, false);
  assert.equal(answer("answerMultiQuestion", 5).status, "accepted");
  assert.equal(answer("answerMultiQuestion", 1).ok, false);
  await turn();
  assert.equal(upstreamDecision(candidate).updatedInput.answers["same question"], "A, C");
});

test("custom text honors exact question scope, option selection and native other-answer support", async t => {
  const h = harness();
  const phone = "a".repeat(32);
  const lease = Symbol();
  const ids = ["00000000-0000-0000-0000-000000000031", "00000000-0000-0000-0000-000000000032",
    "00000000-0000-0000-0000-000000000033"];
  const rows = ids.map(id => ({ id, rawSessionId: id, agentId: "claude-code", cwd: "/fixture/project" }));
  const runtime = new Map(rows.map(row => [row.id, { ...row, agentPid: 10 }]));
  const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: rows }),
    readRuntime: id => runtime.get(id), recipient: () => ({ lease }) });
  mobile.enable(true);
  t.after(() => mobile.enable(false));
  h.others.push(...mobile.clients());
  const primary = h.start(ids[0], true);
  const multi = h.start(ids[1], true);
  multi.entry.toolInput.questions[0].multiSelect = true;
  const locked = h.start(ids[2], true);
  locked.entry.toolInput.questions[0].allowOther = false;
  await turn();

  const [first, second, third] = mobile.local();
  const share = item => mobile.share(item.id, phone, async () => true, () => true);
  const answer = (item, choice, text) =>
    mobile.request({ op: "answerQuestionText", deviceId: phone, requestId: item.id, choice, text });
  assert.equal(await share(first), true);
  assert.equal(mobile.request({ op: "questionsV2", deviceId: phone }).items[0].freeText, true);
  for (const text of ["", "A", "  blank padding  ", "x\ny", "文".repeat(401)]) assert.equal(answer(first, 0, text).ok, false);
  assert.equal(answer(first, 1, "另外选颜色").ok, false);
  assert.equal(answer(first, 0, "另外选颜色").status, "accepted");
  assert.equal(answer(first, 0, "不能重复").ok, false);
  await turn();
  assert.equal(upstreamDecision(primary).updatedInput.answers["same question"], "另外选颜色");
  assert.equal(await share(second), true);
  assert.equal(answer(second, 8, "third").ok, false);
  assert.equal(answer(second, 1, "third, fourth").ok, false);
  assert.equal(answer(second, 1, "另加一项").status, "accepted");
  await turn();
  assert.equal(upstreamDecision(multi).updatedInput.answers["same question"], "A, 另加一项");
  assert.equal(await share(third), true);
  assert.equal(mobile.request({ op: "questionsV2", deviceId: phone }).items[0].freeText, undefined);
  assert.equal(answer(third, 0, "原题不允许自定义").ok, false);
  mobile.revoke(phone);
  assert.equal(answer(third, 0, "原题不允许自定义").ok, false);
  assert.equal(locked.replies.length, 0);
});

test("a form requires all answers and preserves the original questions in a single upstream decision", async t => {
  const h = harness();
  const id = "00000000-0000-0000-0000-000000000041";
  const phone = "a".repeat(32);
  const lease = Symbol();
  const row = { id, rawSessionId: id, agentId: "claude-code", cwd: "/fixture/project" };
  const runtime = { ...row, agentPid: 10 };
  const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: [row] }),
    readRuntime: () => runtime, recipient: () => ({ lease }) });
  mobile.enable(true);
  t.after(() => mobile.enable(false));
  h.others.push(...mobile.clients());
  const original = h.start(id, true);
  original.entry.toolInput.questions.push({ question: "Second question", multiSelect: true,
    options: [{ label: "Red" }, { label: "Blue" }, { label: "Green" }] });
  await turn();
  const [card] = mobile.local();
  assert.equal(card.promptCount, 2);
  assert.equal(await mobile.share(card.id, phone, async () => true, () => true), true);
  for (const op of ["questions", "questionsV2"]) assert.deepEqual(mobile.request({ op, deviceId: phone }).items, []);
  const listed = mobile.request({ op: "questionForms", deviceId: phone }).items[0];
  assert.deepEqual(listed.prompts.map(prompt => prompt.question), ["same question", "Second question"]);
  const answer = answers => mobile.request({ op: "answerQuestionForm", deviceId: phone, requestId: card.id, answers });
  assert.equal(answer([{ mask: 1 }]).ok, false);
  assert.equal(answer([{ mask: 3 }, { mask: 1 }]).ok, false);
  assert.equal(answer([{ mask: 1 }, { mask: 8 }]).ok, false);
  assert.equal(mobile.request({ op: "answerQuestion", deviceId: phone, requestId: card.id, choice: 1 }).ok, false);
  assert.equal(original.replies.length, 0);
  const valid = [{ mask: 2 }, { mask: 5, text: "追加" }];
  assert.equal(answer(valid).status, "accepted");
  assert.equal(answer(valid).ok, false);
  await turn();
  assert.deepEqual(upstreamDecision(original).updatedInput.answers, { "same question": "B", "Second question": "Red, Green, 追加" });
});

test("a changed file requires a fresh read request even when the relative path stays the same", async t => {
  const dir = fs.realpathSync.native(fs.mkdtempSync(path.join(os.tmpdir(), "clawd-read-version-")));
  const file = path.join(dir, "source.txt");
  const other = path.join(dir, "prior.txt");
  fs.writeFileSync(file, "initial");
  t.after(() => {
    for (const name of [file, other]) fs.rmSync(name, { force: true });
    fs.rmdirSync(dir);
  });
  const h = harness();
  const id = "00000000-0000-0000-0000-000000000012";
  const row = { id, rawSessionId: id, agentId: "claude-code", cwd: dir, agentPid: 12, pidReachable: true };
  const phone = "b".repeat(32);
  const device = { lease: Symbol() };
  const approvals = createMobileQuestions({ ...h.deps, approval: true,
    readSessions: () => ({ sessions: [row] }), readRuntime: () => row, recipient: () => device });
  t.after(() => approvals.enable(false));
  approvals.enable(true);
  h.others.push(...approvals.clients());
  const start = async () => {
    const pending = h.start(id, false, { file_path: file });
    await turn();
    const [card] = approvals.local();
    return { pending, share: confirm => approvals.share(card.id, phone, confirm, () => true),
      answer: () => approvals.request({ op: "answerReadApproval", requestId: card.id, deviceId: phone, choice: 0 }) };
  };
  const first = await start();
  assert.equal(await first.share(async () => { fs.appendFileSync(file, " edited"); return true; }), false);
  assert.equal(first.pending.replies.length, 0);
  const second = await start();
  assert.equal(await second.share(async () => true), true);
  fs.renameSync(file, other);
  fs.writeFileSync(file, "initial edited");
  assert.equal(second.answer().ok, false);
  assert.equal(second.pending.replies.length, 0);
  const third = await start();
  assert.equal(await third.share(async () => true), true);
  assert.equal(third.answer().status, "accepted");
  await turn();
  assert.equal(upstreamDecision(third.pending).behavior, "allow");
});

test("independent file-read approval binds to the desktop, file and one explicitly selected phone", async t => {
  const dir = fs.realpathSync.native(fs.mkdtempSync(path.join(os.tmpdir(), "clawd-local-read-")));
  const source = path.join(dir, "source.txt");
  const hidden = path.join(dir, ".env");
  fs.writeFileSync(source, "Synthetic value");
  fs.writeFileSync(hidden, "Synthetic hidden file");
  t.after(() => {
    for (const file of [source, hidden]) fs.rmSync(file, { force: true });
    fs.rmdirSync(dir);
  });
  const h = harness();
  const ids = Array.from({ length: 7 }, (_, n) => "00000000-0000-0000-0000-00000000000" + n);
  const peers = new Map([["a".repeat(32), { lease: Symbol() }], ["b".repeat(32), { lease: Symbol() }]]);
  const [a, b] = peers.keys();
  const rows = ids.map(id => ({ id, rawSessionId: id, agentId: "claude-code", cwd: dir }));
  const live = new Map(rows.map(row => [row.id, { ...row, agentPid: 10, pidReachable: true }]));
  let dnd = false;
  const approvals = createMobileQuestions({ ...h.deps, approval: true, readSessions: () => ({ sessions: rows }),
    readRuntime: id => live.get(id), recipient: id => peers.get(id),
    isPermissionEntryLive: entry => !dnd && h.api.isPermissionEntryLive(entry) });
  t.after(() => approvals.enable(false));
  const request = (deviceId, op = "readApprovals", fields = {}) => approvals.request({ op, deviceId, ...fields });
  assert.deepEqual(approvals.clients(), []);
  approvals.enable(true);
  h.others.push(...approvals.clients());
  const first = h.start(ids[0], false, { file_path: source });
  const second = h.start(ids[1], false, { file_path: source });
  h.start(ids[2]);
  h.start(ids[3], false, { file_path: hidden });
  h.start(ids[4], false, { file_path: source, offset: 1 });
  h.start(ids[5], false, { file_path: dir + path.sep + ".." + path.sep + path.basename(dir) + path.sep + "source.txt" });
  h.start(ids[6], true);
  await turn();
  const [left, right] = approvals.local();
  assert.equal(approvals.local().length, 2);
  assert.equal(left.question, "source.txt");
  assert.equal(right.question, "source.txt");
  assert.notEqual(left.sessionCode, right.sessionCode);
  assert.deepEqual(request(a).items, []);
  assert.equal(await approvals.share(left.id, a, async () => true, () => true), true);
  assert.deepEqual(request(b).items, []);
  const [card] = request(a).items;
  assert.equal(card.path, "source.txt");
  assert.equal(card.tool, "Read");
  assert.ok(!JSON.stringify(card).includes(dir));
  assert.equal(request(a, "questions").ok, false);
  assert.equal(request(a, "answerQuestion", { requestId: left.id, choice: 0 }).ok, false);
  assert.equal(request(a, "answerReadApproval", { requestId: left.id, choice: 0 }).status, "accepted");
  assert.equal(request(a, "answerReadApproval", { requestId: left.id, choice: 1 }).ok, false);
  await turn();
  assert.equal(upstreamDecision(first).behavior, "allow");
  assert.equal(second.replies.length, 0);

  assert.equal(await approvals.share(right.id, b, async () => true, () => true), true);
  dnd = true;
  assert.equal(request(b, "answerReadApproval", { requestId: right.id, choice: 0 }).ok, false);
  dnd = false;
  assert.equal(request(b, "answerReadApproval", { requestId: right.id, choice: 1 }).ok, false);
  assert.equal(second.replies.length, 0);
  const third = h.start(ids[1], false, { file_path: source });
  await turn();
  const [retry] = approvals.local();
  assert.equal(await approvals.share(retry.id, b, async () => true, () => true), true);
  assert.equal(request(b, "answerReadApproval", { requestId: retry.id, choice: 1 }).status, "accepted");
  await turn();
  assert.equal(upstreamDecision(third).behavior, "deny");
});

test("one-shot access and response use the exact upstream request, including identical cards", async t => {
  const { start, inbox, a, b, epochA, epochB } = inboxHarness(t);
  const first = start("first");
  const second = start("second");
  await turn();
  const [one, two] = inbox.localRequests();
  assert.equal(one.detail, two.detail);
  assert.notEqual(one.id, two.id);
  assert.deepEqual(inbox.requestsFor(a, epochA), []);
  assert.equal(inbox.decide(one.id, a, epochA, "allow"), false);
  assert.equal(inbox.shareOnce(one.id, a), true);
  assert.equal(inbox.shareOnce(one.id, b), false);
  assert.equal(inbox.shareOnce(two.id, b), true);
  assert.deepEqual(inbox.requestsFor(a, epochA), [one]);
  assert.deepEqual(inbox.requestsFor(b, epochB), [two]);
  assert.equal(inbox.decide(one.id, b, epochB, "allow"), false);
  assert.equal(inbox.decide(one.id, a, epochA, { action: "session-trust" }), false);
  assert.equal(inbox.decide(one.id, a, epochA, "allow"), true);
  assert.equal(inbox.decide(one.id, a, epochA, "deny"), false);
  assert.equal(inbox.decide(two.id, b, epochB, "deny"), true);
  await turn();
  assert.equal(first.replies.length, 1);
  assert.equal(second.replies.length, 1);
  assert.equal(upstreamDecision(first).behavior, "allow");
  assert.equal(upstreamDecision(second).behavior, "deny");
});

test("send only an offered single-choice answer in the upstream indexed format", async t => {
  const { start, inbox, a, epochA } = inboxHarness(t);
  const call = start("choice", true);
  await turn();
  const [question] = inbox.localRequests();
  assert.equal(question.kind, "question");
  assert.deepEqual(question.options.map(option => option.label), ["A", "B"]);
  assert.equal(inbox.shareOnce(question.id, a), true);
  for (const invalid of ["B", 2, [], { 0: "B" }, "allow"]) {
    assert.equal(inbox.decide(question.id, a, epochA, invalid), false);
  }
  assert.equal(inbox.decide(question.id, a, epochA, 1), true);
  await turn();
  assert.equal(call.replies.length, 1);
  const decision = upstreamDecision(call);
  assert.equal(decision.behavior, "allow");
  assert.equal(decision.updatedInput.answers["same question"], "B");
});

test("desktop decision, grant expiry, changed runtime, and time expiry invalidate staged actions", async t => {
  const { api, start, inbox, a, b, epochA, epochB, advance, grants, targetOverrides } = inboxHarness(t);
  const desktop = start("desktop-first");
  const revoked = start("revoked");
  const changed = start("changed");
  const expired = start("expired");
  await turn();
  const [one, two, three, four] = inbox.localRequests();
  for (const request of [one, two]) assert.equal(inbox.shareOnce(request.id, a), true);
  for (const request of [three, four]) assert.equal(inbox.shareOnce(request.id, b), true);
  api.resolvePermissionEntry(desktop.entry, "deny");
  assert.equal(inbox.decide(one.id, a, epochA, "allow"), false);
  grants.delete(a);
  inbox.invalidateDevice(a);
  grants.set(a, "3".repeat(32));
  assert.equal(inbox.decide(two.id, a, epochA, "allow"), false);
  assert.equal(inbox.shareOnce(two.id, a), false);
  targetOverrides.set(changed.entry, "isolated:changed:generation-2");
  assert.equal(inbox.decide(three.id, b, epochB, "allow"), false);
  assert.deepEqual(inbox.requestsFor(b, epochB), [four]);
  advance(60_000);
  assert.equal(inbox.decide(four.id, b, epochB, "allow"), false);
  await turn();
  assert.equal(desktop.replies.length, 1);
  assert.equal(upstreamDecision(desktop).behavior, "deny");
  assert.deepEqual([revoked, changed, expired].map(entry => entry.replies.length), [0, 0, 0]);
});

test("changed or unsupported choices do not share or execute, and grant epochs never follow revocation", async t => {
  const { start, inbox, a, epochA, grants } = inboxHarness(t);
  const multi = start("multi", true);
  multi.entry.toolInput.questions[0].multiSelect = true;
  multi.entry.toolInput.questions[0].options[0].label = "Ambiguous, label";
  const animated = start("mutable-choice", true);
  const approval = start("epoch-change");
  await turn();
  const [question, request] = inbox.localRequests();
  assert.equal(inbox.localRequests().length, 2);
  assert.equal(inbox.shareOnce(question.id, a), true);
  assert.equal(inbox.shareOnce(request.id, a), true);
  animated.entry.toolInput.questions[0].options[0].label = "Different";
  assert.equal(inbox.decide(question.id, a, epochA, 0), false);
  const newEpoch = "4".repeat(32);
  grants.set(a, newEpoch);
  assert.equal(inbox.decide(request.id, a, epochA, "allow"), false);
  assert.deepEqual(inbox.requestsFor(a, newEpoch), []);
  assert.equal(inbox.shareOnce(request.id, a), false);
  await turn();
  assert.deepEqual([multi, animated, approval].map(entry => entry.replies.length), [0, 0, 0]);
});

test("pinned upstream invokes approval and question callbacks before registration; identical cards stay distinct", async () => {
  const { start } = harness();
  for (const question of [false, true]) {
    const first = start("one", question);
    const second = start("two", question);
    const third = start("one", question);
    assert.deepEqual(first.payload, second.payload);
    assert.notEqual(first.signal, second.signal);
    for (const call of [first, second, third]) {
      assert.equal(call.kind, question ? "question" : "approval");
      assert.equal(call.registered, false);
      assert.equal(call.entry.remoteApprovalRequests[0].signal, call.signal);
      const binding = await call.binding;
      assert.ok(binding?.live());
      assert.equal(JSON.stringify(binding), "{}");
      assert.ok(Object.isFrozen(binding));
      for (const candidate of [first, second, third]) {
        assert.equal(binding.matches(candidate.entry), candidate === call);
      }
      binding.invalidate();
      call.resolve(null);
    }
  }
});

test("desktop resolves first; the pinned resolver ignores a late remote allow", async () => {
  const { api, start } = harness();
  const call = start("desktop");
  const binding = await call.binding;
  assert.ok(binding.live());
  api.resolvePermissionEntry(call.entry, "deny");
  assert.ok(call.signal.aborted);
  assert.equal(binding.live(), false);
  call.resolve("allow");
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(call.replies.length, 1);
  assert.equal(JSON.parse(call.replies[0]).hookSpecificOutput.decision.behavior, "deny");
  assert.equal(api.pendingPermissions.length, 0);
});

test("missing, unknown, reused or ambiguous registrations fail closed without retry", async () => {
  for (const fault of ["missing", "duplicate", "other-entry", "other-client", "controller", "abort", "closed"]) {
    const { api, start, bind } = harness();
    for (const signal of [null, undefined, {}, AbortSignal.abort(), new AbortController().signal]) {
      assert.equal(await bind(signal), null);
    }
    const call = start(fault);
    const { entry } = call;
    const [request] = entry.remoteApprovalRequests;
    if (fault === "missing") entry.remoteApprovalRequests = [];
    if (fault === "duplicate") entry.remoteApprovalRequests.push({ ...request });
    if (fault === "other-entry") api.pendingPermissions.push({ ...entry });
    if (fault === "other-client") request.client = { ...request.client };
    if (fault === "controller") request.controller = new AbortController();
    if (fault === "abort") request.controller.abort();
    if (fault === "closed") entry.res.closed = true;
    assert.equal(await call.binding, null, fault);
    entry.remoteApprovalRequests = [request];
    assert.equal(await bind(call.signal), null);
    call.resolve(null);
  }
});

test("an observed invalidation is terminal even if the original objects return", async () => {
  for (const fault of ["entry", "request", "response", "client", "profile", "session", "delayed",
    "closed", "destroyed", "headersSent", "writableEnded", "writableFinished", "close", "finish", "abort"]) {
    const { api, start, bind } = harness();
    const call = start(fault);
    const binding = await call.binding;
    const { entry, signal } = call;
    const [request] = entry.remoteApprovalRequests;
    const { client } = request;
    const { res } = entry;
    assert.ok(binding.matches(entry));
    assert.equal(await bind(signal), null);
    if (fault === "entry") api.pendingPermissions[0] = { ...entry };
    else if (fault === "request") entry.remoteApprovalRequests[0] = { ...request };
    else if (fault === "response") entry.res = new EventEmitter();
    else if (fault === "client") request.client = { ...client };
    else if (fault === "profile") entry.profileId = "ssh";
    else if (fault === "session") entry.sessionId = "different";
    else if (fault === "delayed") entry._delayedResolve = true;
    else if (fault === "close" || fault === "finish") res.emit(fault);
    else if (fault === "abort") request.controller.abort();
    else res[fault] = true;
    assert.equal(binding.live(), false, fault);
    api.pendingPermissions[0] = entry;
    entry.remoteApprovalRequests[0] = request;
    request.client = client;
    Object.assign(entry, { res, profileId: "local", sessionId: fault, _delayedResolve: false });
    delete res[fault];
    assert.equal(binding.matches(entry), false);
    assert.equal(res.listenerCount("close") + res.listenerCount("finish"), 0);
    assert.equal(await bind(signal), null);
    call.resolve(null);
  }
});

test("malformed responses, throwing hooks and immediate close during registration never escape", async () => {
  for (const fault of ["plain", "no-remove", "throw", "close", "abort", "throw-cleanup", "noop"]) {
    const { start } = harness();
    const call = start(fault);
    const { entry } = call;
    const { res } = entry;
    const fail = () => { throw Error("broken stream"); };
    if (fault === "plain") entry.res = {};
    if (fault === "no-remove") res.removeListener = null;
    const on = res.on.bind(res);
    res.on = (event, fn) => {
      if (fault === "noop") return;
      if (event === "finish" && fault === "throw") fail();
      on(event, fn);
      if (event === "close" && fault === "close") res.emit("close");
      if (event === "close" && fault === "abort") entry.remoteApprovalRequests[0].controller.abort();
    };
    if (fault === "throw-cleanup") {
      res.removeListener = fail;
      res.on = fail;
    }
    assert.equal(await call.binding, null, fault);
    assert.equal(res.listenerCount("close") + res.listenerCount("finish"), 0, fault);
    call.resolve(null);
  }
});

test("broken cleanup does not interrupt downstream listeners; probe failures never reactivate", async () => {
  const { start, deps } = harness();
  const call = start("cleanup");
  const binding = await call.binding;
  const fail = () => { throw Error("unavailable"); };
  call.entry.res.removeListener = fail;
  let observed = false;
  call.entry.res.on("close", () => { observed = true; });
  call.entry.res.emit("close");
  assert.ok(observed);
  assert.equal(binding.live(), false);
  call.resolve(null);
  const other = start("registry");
  const probe = createApprovalBinder({ ...deps, pending: fail });
  assert.equal(await probe(new AbortController().signal), null);
  const real = await other.binding;
  const requests = other.entry.remoteApprovalRequests;
  Object.defineProperty(other.entry, "remoteApprovalRequests", { configurable: true, get: fail });
  assert.equal(real.live(), false);
  Object.defineProperty(other.entry, "remoteApprovalRequests", { value: requests });
  assert.equal(real.live(), false);
  other.resolve(null);
});

test("a synchronous abort, close or finish during a positive probe invalidates the current call", async () => {
  for (const event of ["abort", "close", "finish"]) {
    for (const method of ["bind", "live", "matches"]) {
      let armed = method === "bind";
      let fired = false;
      const { start } = harness(entry => {
        if (!armed) return;
        armed = false;
        fired = true;
        if (event === "abort") entry.remoteApprovalRequests[0].controller.abort();
        else entry.res.emit(event);
      });
      const call = start(method);
      const binding = await call.binding;
      if (method === "bind") assert.equal(binding, null);
      else {
        assert.ok(binding.live());
        armed = true;
        assert.equal(binding[method](call.entry), false);
        assert.equal(binding.live(), false);
        assert.equal(binding.matches(call.entry), false);
      }
      assert.ok(fired);
      call.resolve(null);
    }
  }
});

test("all binders for one client share a single signal claim, including before microtask and after invalidation", async () => {
  const { start, deps } = harness();
  const second = createApprovalBinder(deps);
  const call = start("single");
  const duplicate = second(call.signal);
  const first = await call.binding;
  assert.ok(first.matches(call.entry));
  assert.equal(await duplicate, null);
  first.invalidate();
  assert.equal(await createApprovalBinder(deps)(call.signal), null);
  call.resolve(null);
});

test("pre-registration candidate replacement is rejected; remote identity starts at the first observed record", async () => {
  const { start, api } = harness();
  const first = start("entry");
  api.pendingPermissions[0] = { ...first.entry };
  assert.equal(await first.binding, null);
  first.resolve(null);

  const second = start("remote");
  const requests = second.entry.remoteApprovalRequests;
  const original = requests[0];
  // A record carrying the exact same references is indistinguishable from
  // the one upstream created before this binder first reads the registry.
  requests[0] = { ...original };
  const binding = await second.binding;
  assert.ok(binding.matches(second.entry));
  requests[0] = original;
  assert.equal(binding.live(), false);
  second.resolve(null);
});

test("two remote clients on one entry bind only their own signals and only the first decision wins", async () => {
  const { start, deps, others, bind } = harness();
  const result = Promise.withResolvers();
  let otherSignal, otherBinding;
  const client = {
    requestApproval(payload, { signal }) {
      otherSignal = signal;
      otherBinding = otherBind(signal);
      return result.promise;
    },
  };
  const otherBind = createApprovalBinder({ ...deps, client });
  others.push({ name: "second", client });
  const call = start("shared");
  assert.equal(call.entry.remoteApprovalRequests.length, 2);
  assert.notEqual(call.signal, otherSignal);
  assert.equal(await bind(otherSignal), null);
  assert.equal(await otherBind(call.signal), null);
  const a = await call.binding;
  const b = await otherBinding;
  assert.ok(a.matches(call.entry));
  assert.ok(b.matches(call.entry));
  result.resolve("deny");
  call.resolve("allow");
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(call.replies.length, 1);
  assert.equal(JSON.parse(call.replies[0]).hookSpecificOutput.decision.behavior, "deny");
  assert.equal(a.live(), false);
  assert.equal(b.live(), false);
});

for (const approval of [true, false]) test(`a Windows ${approval ? "approval" : "question"} survives a status refresh only for the original verified Claude process`, async t => {
  for (const change of ["reuse", "exit", "project", "ambiguous", "stable"]) {
    const h = harness();
    const phone = "a".repeat(32);
    const id = "00000000-0000-0000-0000-000000000091";
    const dir = fs.realpathSync.native(fs.mkdtempSync(path.join(os.tmpdir(), "clawd-identity-")));
    const source = path.join(dir, "same.txt");
    fs.writeFileSync(source, "Synthetic value");
    t.after(() => {
      fs.rmSync(source, { force: true });
      fs.rmdirSync(dir);
    });
    const row = { id, rawSessionId: id, agentId: "claude-code", cwd: dir };
    let runtime = { ...row, agentPid: 123, pidReachable: true };
    let birth = "134123456789012345";
    let rows = [row];
    const direct = { lease: Symbol() };
    const mobile = createMobileQuestions({ ...h.deps, readSessions: () => ({ sessions: rows }),
      readRuntime: () => runtime, processIdentity: () => birth, recipient: () => direct, approval });
    t.after(() => mobile.enable(false));
    mobile.enable(true);
    h.others.push(...mobile.clients());
    const original = h.start(id, !approval, { file_path: source });
    await turn();
    const [item] = mobile.local();
    assert.equal(await mobile.share(item.id, phone, async () => true, () => true), true);
    const answer = () => mobile.request({ op: approval ? "answerReadApproval" : "answerQuestion", requestId: item.id, deviceId: phone, choice: 1 });
    const saved = runtime;
    runtime = { ...runtime, state: "notification" };
    if (change === "reuse") birth = "134123456789012346";
    if (change === "exit") birth = null;
    if (change === "project") runtime.cwd = path.join(dir, "other");
    if (change === "ambiguous") rows = [row, { ...row, id: "different" }];
    assert.equal(answer().ok, change === "stable", change);
    runtime = saved;
    rows = [row];
    birth = "134123456789012345";
    assert.equal(answer().ok, false);
    await turn();
    assert.equal(original.replies.length, change === "stable" ? 1 : 0, change);
  }
});
