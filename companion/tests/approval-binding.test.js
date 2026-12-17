"use strict";

const assert = require("node:assert/strict");
const test = require("node:test");
const { execFileSync } = require("node:child_process");
const { EventEmitter } = require("node:events");
const vm = require("node:vm");
const { createApprovalBinder } = require("../host/approval-binding");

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

function harness(probe) {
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
    getRemoteApprovalClients: () => [{ name: "test", client }, ...others],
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
  function start(sessionId, question = false) {
    const agentId = "claude-code";
    const toolName = question ? "AskUserQuestion" : "Bash";
    const toolInput = question ? { questions: [{ question: "same question", options: [{ label: "A" }, { label: "B" }] }] }
      : { description: "same description" };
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
