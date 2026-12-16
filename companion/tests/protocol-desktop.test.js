"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { createDesktop } = require("../protocol/desktop");
const f = require("../protocol/fixtures.json");

const desktop = (computer = "pc-a", now = () => 1000) =>
  createDesktop({ computer, device: "phone-1", now });

function open(pc, request = f.hello) {
  const link = pc.connect();
  const welcome = link.request(request);
  assert.equal(welcome.type, "welcome");
  return { ...link, welcome };
}

function rejects(result, code) {
  assert.deepEqual(result, { type: "error", code });
}

test("shared vectors: disconnect after send, query after reconnect, replay simulated reply", () => {
  const pc = desktop();
  const first = open(pc);
  assert.deepEqual(first.welcome, f.welcome);
  assert.deepEqual(first.request(f.send), f.queued);
  first.close();
  rejects(first.request(f.query), "DISCONNECTED");
  assert.equal(pc.advance("op-1", "running").status, "running");
  assert.deepEqual(pc.advance("op-1", "completed"), f.completed);
  const second = open(pc);
  assert.deepEqual(second.request(f.query), f.completed);
  assert.deepEqual(second.request(f.replay), f.events);
  assert.equal(pc.deliveries(), 1);
});

test("identical project and session names on two computers never substitute for the bound target", () => {
  const a = desktop();
  const b = desktop("pc-b");
  const left = open(a);
  const right = open(b);
  const [session] = right.welcome.sessions;
  assert.equal(session.project, left.welcome.sessions[0].project);
  assert.equal(session.target.session, f.send.target.session);
  rejects(right.request(f.send), "WRONG_TARGET");
  rejects(right.request(f.replay), "WRONG_TARGET");
  rejects(right.request(f.query), "WRONG_TARGET");
  for (const key of ["computer", "environment", "agent", "profile", "session"]) {
    rejects(left.request({ ...f.send, target: { ...f.send.target, [key]: "other" } }), "WRONG_TARGET");
  }
  assert.equal(a.deliveries(), 0);
  assert.equal(b.deliveries(), 0);
  const targeted = { ...f.send, target: session.target };
  assert.deepEqual(right.request(targeted), { ...f.queued, target: session.target });
  assert.equal(a.deliveries(), 0);
  assert.equal(b.deliveries(), 1);
  b.advance("op-1", "running");
  b.advance("op-1", "completed");
  assert.equal(right.request({ ...f.replay, target: session.target }).events[2].reply, "hello from pc-b");
  assert.deepEqual(left.request(f.replay).events, []);
});

test("handshake rejects incompatible major, ignores optional fields, narrows capabilities", () => {
  const pc = desktop();
  const link = pc.connect();
  rejects(link.request(f.send), "HELLO_REQUIRED");
  assert.deepEqual(link.request({ ...f.hello, extra: true, minor: 42, capabilities: ["send", "read", "new"] }), f.welcome);
  rejects(link.request({ ...f.hello, major: 2 }), "INCOMPATIBLE");
  rejects(link.request(f.send), "HELLO_REQUIRED");
  const restricted = open(pc, { ...f.hello, capabilities: ["read"] });
  restricted.welcome.sessions[0].capabilities.push("send");
  rejects(restricted.request(f.send), "DENIED");
  assert.deepEqual(open(pc, { ...f.hello, capabilities: ["send"] }).welcome.sessions, []);
  assert.equal(pc.deliveries(), 0);
});

test("live device and session grants, approval state and final revocation are checked for each call", () => {
  const pc = desktop();
  const link = open(pc);
  pc.setAwaitingApproval(true);
  rejects(link.request(f.send), "APPROVAL_PENDING");
  assert.deepEqual(open(pc).welcome.sessions[0].capabilities, ["read"]);
  pc.setAwaitingApproval(false);
  pc.setPermissions(["read"]);
  rejects(link.request(f.send), "DENIED");
  pc.setPermissions(["read", "send"]);
  pc.setSessionPermissions([]);
  assert.deepEqual(open(pc).welcome.sessions, []);
  for (const request of [f.query, f.send, f.replay]) rejects(link.request(request), "DENIED");
  pc.setSessionPermissions(["read", "send"]);
  assert.deepEqual(link.request(f.send), f.queued);
  pc.setSessionPermissions(["read"]);
  rejects(link.request(f.send), "DENIED");
  assert.deepEqual(link.request(f.query), f.queued);
  pc.revoke();
  for (const request of [f.hello, f.send, f.query, f.replay]) rejects(link.request(request), "DENIED");
  rejects(pc.connect().request(f.hello), "DENIED");
  assert.equal(pc.deliveries(), 1);
});

test("old channel, operation ID, target and replay cursor cannot migrate across an agent restart", () => {
  const pc = desktop();
  const old = open(pc);
  old.request(f.send);
  pc.restart();
  const fresh = open(pc);
  const target = fresh.welcome.sessions[0].target;
  assert.equal(target.generation, 2);
  rejects(old.request({ ...f.send, target }), "STALE_GENERATION");
  for (const request of [f.query, f.send, f.replay]) rejects(fresh.request(request), "STALE_GENERATION");
  rejects(fresh.request({ ...f.send, target }), "CONFLICT");
  rejects(fresh.request({ ...f.query, target }), "CONFLICT");
  assert.equal(pc.advance("op-1", "running"), false);
  assert.deepEqual(fresh.request({ ...f.replay, target }).events, []);
  rejects(fresh.request({ ...f.replay, target, after: 1 }), "INVALID_CURSOR");
  assert.equal(pc.deliveries(), 1);
});

test("idempotent send never repeats a delivery and cannot replace content or deadline", () => {
  let time = 1000;
  const pc = desktop("pc-a", () => time);
  const { request } = open(pc);
  rejects(request({ ...f.send, deadline: time }), "EXPIRED");
  assert.deepEqual(request(f.send), f.queued);
  assert.deepEqual(open(pc).request(f.send), f.queued);
  rejects(request({ ...f.send, deadline: 3000 }), "CONFLICT");
  rejects(request({ ...f.send, text: "different" }), "CONFLICT");
  assert.equal(pc.advance("op-1", "completed"), false);
  assert.equal(pc.advance("op-1", "failed").status, "failed");
  assert.equal(pc.advance("op-1", "running"), false);
  time = 4000;
  assert.equal(request(f.query).status, "failed");
  assert.equal(request(f.send).status, "failed");
  assert.equal(pc.deliveries(), 1);
  assert.ok(request(f.replay).events.every(event => !Object.hasOwn(event, "reply")));
});

test("unknown result remains query-only across reconnects", () => {
  const pc = desktop();
  const { request } = open(pc);
  assert.equal(request(f.query).status, "unknown");
  rejects(open(pc).request(f.send), "CONFLICT");
  assert.equal(pc.advance("op-1", "running"), false);
  assert.equal(request(f.query).status, "unknown");
  assert.deepEqual(request(f.replay).events, []);
  assert.equal(pc.deliveries(), 0);
});

test("strict JSON shape, identity, text bounds, deadlines and operation IDs", () => {
  const pc = desktop();
  for (const patch of [{ minor: -1 }, { major: "1" }, { device: "phone-2" },
    { capabilities: ["read", "read"] }, { capabilities: [null] }]) {
    rejects(pc.connect().request({ ...f.hello, ...patch }), "INVALID_REQUEST");
  }
  const { request } = open(pc);
  for (const patch of [{ target: null }, { target: { ...f.send.target, project: "Atlas" } },
    { target: { ...f.send.target, generation: 0 } }, { device: "phone-2" }, { type: "advance" },
    { operationId: "a".repeat(65) }, { operationId: [] }, { operationId: "a/b" },
    { deadline: 1.1 }, { deadline: Number.MAX_SAFE_INTEGER + 1 }, { attachments: [] },
    { text: "  " }, { text: "\u0000test" }, { text: "\ud800" }, { text: "文".repeat(1366) }]) {
    rejects(request({ ...f.send, ...patch }), "INVALID_REQUEST");
  }
  for (const req of [null, [], 1, { ...f.query, text: "not allowed" }, { ...f.replay, after: -1 }]) {
    rejects(request(req), "INVALID_REQUEST");
  }
  assert.equal(pc.deliveries(), 0);
  assert.equal(request({ ...f.send, text: "文".repeat(1365) + "!" }).status, "queued");
});

test("cursor pagination uses sequence, preserves event snapshots and refuses unbounded growth", () => {
  const pc = desktop();
  const { request } = open(pc);
  for (let n = 1; n <= 256; n++) assert.equal(request({ ...f.send, operationId: "op-" + n }).status, "queued");
  rejects(request({ ...f.send, operationId: "op-257" }), "CAPACITY");
  assert.deepEqual(request(f.query), f.queued);
  assert.deepEqual(request(f.send), f.queued);
  const first = request(f.replay);
  assert.equal(first.cursor, 64);
  first.events[0].status = "completed";
  first.target.computer = "pc-b";
  assert.deepEqual(request(f.replay).events[0], f.events.events[0]);
  const second = request({ ...f.replay, after: first.cursor });
  assert.equal(second.events[0].seq, 65);
  assert.equal(second.cursor, 128);
  assert.deepEqual(request({ ...f.replay, after: 256 }).events, []);
  rejects(request({ ...f.replay, after: 257 }), "INVALID_CURSOR");
  assert.equal(pc.deliveries(), 256);
});
