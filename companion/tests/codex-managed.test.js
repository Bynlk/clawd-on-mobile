"use strict";

const assert = require("node:assert/strict");
const test = require("node:test");
const path = require("node:path");
const { PassThrough } = require("node:stream");
const { EventEmitter } = require("node:events");
const { createInterface } = require("node:readline");
const { createManagedCodex } = require("../host/codex-managed");

const thread = "07ac6344-38f5-4f22-8b48-f3d5e1151dc9";
const turn = "15a8c1b8-076e-4139-a2c2-32ec13a831f6";
const phone = "a".repeat(32);

function fixture(t, background = false) {
  const outgoing = [];
  const child = new EventEmitter();
  child.stdin = new PassThrough();
  child.stdout = new PassThrough();
  child.stderr = new PassThrough();
  child.exitCode = null;
  child.kill = () => { child.exitCode = 0; child.emit("exit", 0); };
  const signal = value => child.stdout.write(JSON.stringify(value) + "\n");
  const lines = createInterface({ input: child.stdin });
  lines.on("line", line => {
    const request = JSON.parse(line);
    outgoing.push(request);
    if (request.method === "initialize") signal({ id: request.id, result: {} });
    if (request.method === "thread/start") {
      assert.equal(request.params.sandbox, "read-only");
      const expected = config.allowCommands ? "on-request" : "never";
      assert.equal(request.params.approvalPolicy, expected);
      signal({ id: request.id, result: { thread: { id: thread }, model: "fixture", sandbox: { type: "readOnly" }, approvalPolicy: expected } });
    }
    if (request.method === "turn/start") {
      assert.equal(request.params.collaborationMode.mode, "plan");
      signal({ method: "turn/started", params: { threadId: thread, turn: { id: turn } } });
      signal({ id: request.id, result: { turn: { id: turn } } });
    }
  });
  const config = { executable: path.resolve("codex.exe"), cwd: path.resolve("isolated-workspace"), home: path.resolve("isolated-profile"), env: {} };
  let lease = Symbol();
  const codex = createManagedCodex({ recipient: id => id === phone ? { lease, code: "Fixture", background } : null,
    launch(exe, args, options) {
      assert.equal(exe, config.executable);
      assert.deepEqual(args, ["app-server", "--stdio"]);
      assert.equal(options.env.CODEX_HOME, config.home);
      assert.equal(options.cwd, config.cwd);
      return child;
    } });
  t.after(() => { codex.stop(); lines.close(); child.kill(); });
  const question = (threadId = thread, requestId = 17) => signal({ method: "item/tool/requestUserInput", id: requestId,
    params: { threadId, turnId: turn, questions: [{ id: "choice", question: "Fixture question", options: [
      { label: "First", description: "First option" }, { label: "Second", description: "Second option" },
    ] }] } });
  return { codex, config, question, signal, outgoing, lease: () => lease, rotate: () => { lease = Symbol(); } };
}

test("managed Codex answers the exact question once on its original native connection", async t => {
  const f = fixture(t);
  assert.equal(await f.codex.start(f.config), true);
  assert.equal(await f.codex.start(f.config), false);
  assert.equal(await f.codex.prompt("Plan an isolated test"), true);
  f.question("ffffffff-ffff-ffff-ffff-ffffffffffff");
  assert.equal(f.codex.snapshot().question, null);
  f.question();
  const { id } = f.codex.snapshot().question;
  assert.equal(f.codex.request({ op: "questionForms", deviceId: phone }), null);
  assert.equal(await f.codex.share(id, phone, async ({ request }) => request.agent === "Codex", () => true), true);
  const card = f.codex.request({ op: "questionForms", deviceId: phone });
  assert.equal(card.id, id);
  assert.equal(card.question, "Codex · Fixture question");
  assert.equal(f.codex.request({ op: "questionForms", deviceId: "b".repeat(32) }), null);
  const answer = { op: "answerQuestion", deviceId: phone, requestId: id, choice: 1 };
  assert.deepEqual(f.codex.request(answer), { ok: true, status: "accepted" });
  assert.equal(f.codex.request(answer), null);
  assert.deepEqual(f.outgoing.filter(value => value.id === 17), [{ id: 17, result: { answers: { choice: { answers: ["Second"] } } } }]);
});

test("a managed relay ticket cannot be opened or decided via direct transport", async t => {
  const f = fixture(t, true);
  await f.codex.start(f.config);
  await f.codex.prompt("Plan a fixture");
  f.question();
  const { id } = f.codex.snapshot().question;
  assert.equal(await f.codex.share(id, phone, async () => true, () => true, "question", true), true);
  const list = { op: "questionForms", deviceId: phone };
  assert.equal(f.codex.request(list), null);
  assert.equal(f.codex.request(list, true).id, id);
  const answer = { op: "answerQuestion", deviceId: phone, requestId: id, choice: 1 };
  assert.equal(f.codex.request(answer), null);
  assert.equal(f.codex.request(answer, true).status, "accepted");
  assert.equal(f.codex.request(answer, true), null);
  assert.equal(f.outgoing.filter(value => value.id === 17).length, 1);
});

test("managed Codex does not forward approval requests or stale phone decisions", async t => {
  const f = fixture(t);
  await f.codex.start(f.config);
  await f.codex.prompt("Plan a fixture");
  f.signal({ method: "item/commandExecution/requestApproval", id: 19, params: { threadId: thread, turnId: turn } });
  assert.equal(f.codex.snapshot().question, null);
  f.question();
  const { id } = f.codex.snapshot().question;
  await f.codex.share(id, phone, async () => true, () => true);
  f.rotate();
  const answer = { op: "answerQuestion", deviceId: phone, requestId: id, choice: 0 };
  assert.equal(f.codex.request(answer), null);
  f.codex.revoke(phone);
  assert.notEqual(f.codex.snapshot().question.id, id);
  assert.equal(f.codex.answer(id, 0), false);
  f.codex.stop();
  assert.equal(f.codex.snapshot().question, null);
  assert.equal(f.outgoing.some(value => value.id === 17 || value.id === 19), false);
});

test("managed command decisions are opt-in, scoped to the project, and only use one-time native choices", async t => {
  const f = fixture(t);
  f.config.allowCommands = true;
  assert.equal(await f.codex.start(f.config), true);
  await f.codex.prompt("Plan a fixture");
  const command = (id, cwd, extra) => f.signal({ method: "item/commandExecution/requestApproval", id,
    params: { threadId: thread, turnId: turn, kind: "command", cwd, command: "Write-Output 'fixture'",
      availableDecisions: ["accept", "cancel", "acceptForSession"], ...extra } });
  command(18, path.resolve("different-cwd"));
  command(19, f.config.cwd, { networkApprovalContext: {} });
  assert.equal(f.codex.snapshot().question, null);
  command(20, f.config.cwd);
  const { id } = f.codex.snapshot().question;
  assert.equal(await f.codex.share(id, phone, async () => true, () => true), false);
  assert.equal(await f.codex.share(id, phone, async () => true, () => true, "command"), true);
  assert.equal(f.codex.request({ op: "questionForms", deviceId: phone }), null);
  assert.equal(f.codex.request({ op: "commandApprovals", deviceId: phone }).command, "Write-Output 'fixture'");
  const answer = { op: "answerCommandApproval", deviceId: phone, requestId: id, choice: 2 };
  assert.deepEqual(f.codex.request(answer), { ok: false, error: "denied" });
  assert.deepEqual(f.codex.request({ ...answer, choice: 1 }), { ok: true, status: "accepted" });
  assert.equal(f.codex.request({ ...answer, choice: 1 }), null);
  assert.deepEqual(f.outgoing.filter(value => [18, 19, 20].includes(value.id)), [{ id: 20, result: { decision: "cancel" } }]);
});

test("managed questionnaires hide from old clients and return all selections under original native IDs", async t => {
  const f = fixture(t);
  await f.codex.start(f.config);
  await f.codex.prompt("Plan a two-question fixture");
  const prompts = ["first_key", "second_key"].map(id => ({ id, question: id, options: [{ label: "A" }, { label: "B" }] }));
  for (const [id, unsupported] of [[18, { isSecret: true }], [19, { options: null }]]) {
    f.signal({ id, method: "item/tool/requestUserInput", params: { threadId: thread, turnId: turn,
      questions: [prompts[0], { ...prompts[1], ...unsupported }] } });
    assert.equal(f.codex.snapshot().question, null);
  }
  f.signal({ id: 20, method: "item/tool/requestUserInput", params: { threadId: thread, turnId: turn, questions: prompts } });
  const { id } = f.codex.snapshot().question;
  assert.equal(await f.codex.share(id, phone, async ({ request }) => request.prompts.length === 2, () => true), true);
  for (const op of ["questions", "questionsV2"]) assert.equal(f.codex.request({ op, deviceId: phone }), null);
  const packet = { op: "answerQuestionForm", deviceId: phone, requestId: id };
  for (const answers of [[{ mask: 1 }], [{ mask: 3 }, { mask: 1 }], [{ mask: 2, text: "raw text" }, { mask: 1 }]]) {
    assert.deepEqual(f.codex.request({ ...packet, answers }), { ok: false, error: "denied" });
  }
  assert.equal(f.codex.request({ op: "questionForms", deviceId: phone }).prompts.length, 2);
  assert.deepEqual(f.codex.request({ ...packet, answers: [{ mask: 2 }, { mask: 1 }] }), { ok: true, status: "accepted" });
  assert.deepEqual(f.outgoing.filter(value => [18, 19, 20].includes(value.id)), [{
    id: 20, result: { answers: { first_key: { answers: ["B"] }, second_key: { answers: ["A"] } } },
  }]);
});

test("managed questions and forms only accept bounded custom text on a native Other choice", async t => {
  const f = fixture(t);
  await f.codex.start(f.config);
  await f.codex.prompt("Plan a custom answer fixture");
  const options = [{ label: "A" }, { label: "B" }];
  const first = { id: "first", question: "First question", options, isOther: true };
  const second = { id: "second", question: "Second question", options, isOther: false };
  f.signal({ id: 21, method: "item/tool/requestUserInput", params: { threadId: thread, turnId: turn, questions: [first, second] } });
  const { id } = f.codex.snapshot().question;
  await f.codex.share(id, phone, async () => true, () => true);
  const card = f.codex.request({ op: "questionForms", deviceId: phone });
  assert.equal(card.prompts[0].freeText, true);
  assert.equal(card.prompts[1].freeText, undefined);
  const packet = { op: "answerQuestionForm", deviceId: phone, requestId: id };
  for (const answers of [
    [{ mask: 1 }, { mask: 0, text: "forbidden" }], [{ mask: 2, text: "mixed" }, { mask: 1 }],
    [{ mask: 0, text: "A" }, { mask: 2 }], [{ mask: 0, text: "x".repeat(401) }, { mask: 2 }],
  ]) assert.deepEqual(f.codex.request({ ...packet, answers }), { ok: false, error: "denied" });
  assert.deepEqual(f.codex.request({ ...packet, answers: [{ mask: 0, text: "自定义答复" }, { mask: 2 }] }),
    { ok: true, status: "accepted" });
  assert.deepEqual(f.outgoing.find(value => value.id === 21), {
    id: 21, result: { answers: { first: { answers: ["自定义答复"] }, second: { answers: ["B"] } } },
  });
  f.signal({ id: 22, method: "item/tool/requestUserInput", params: { threadId: thread, turnId: turn, questions: [first] } });
  const next = f.codex.snapshot().question.id;
  await f.codex.share(next, phone, async () => true, () => true);
  const answer = { op: "answerQuestionText", deviceId: phone, requestId: next, choice: 0, text: "Once" };
  assert.deepEqual(f.codex.request({ ...answer, choice: 1 }), { ok: false, error: "denied" });
  assert.deepEqual(f.codex.request(answer), { ok: true, status: "accepted" });
  assert.equal(f.codex.request(answer), null);
});

test("decision notices only reveal a distinct token for the nominated background lease", async t => {
  const f = fixture(t, true);
  await f.codex.start(f.config);
  await f.codex.prompt("Plan a fixture");
  f.question();
  const id = f.codex.snapshot().question.id;
  assert.equal(f.codex.notice(phone, f.lease()), null);
  await f.codex.share(id, phone, async () => true, () => true);
  const notice = f.codex.notice(phone, f.lease());
  assert.match(notice, /^[0-9a-f]{32}$/);
  assert.notEqual(notice, id);
  assert.equal(f.codex.notice("b".repeat(32), f.lease()), null);
  assert.equal(f.codex.notice(phone, Symbol()), null);
  f.codex.revoke(phone, Symbol());
  assert.equal(f.codex.notice(phone, f.lease()), notice);
  f.codex.revoke(phone, f.lease());
  assert.equal(f.codex.notice(phone, f.lease()), null);
});
