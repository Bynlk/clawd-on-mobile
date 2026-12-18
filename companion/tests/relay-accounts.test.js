"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const { randomBytes } = require("node:crypto");
const { once } = require("node:events");
const { setTimeout: delay } = require("node:timers/promises");
const net = require("node:net");
const { promisify } = require("node:util");
const { execFile } = require("node:child_process");
const os = require("node:os");
const path = require("node:path");
const { initManager, startManager } = require("../relay/manager");
const { request, credential } = require("../relay/manage-client");
const { connectRelay } = require("../relay/client");
const { host } = require("../relay/server");

const key = () => randomBytes(32).toString("hex");
async function fixture(t) {
  const temp = fs.mkdtempSync(path.join(os.tmpdir(), "relay-accounts-"));
  const dir = path.join(temp, "server");
  let service;
  t.after(async () => {
    await service?.close();
    fs.rmSync(temp, { recursive: true, force: true });
  });
  const probe = net.createServer().listen(0, host);
  await once(probe, "listening");
  const port = probe.address().port;
  await new Promise(resolve => probe.close(resolve));
  initManager(dir, host, port);
  assert.throws(() => initManager(dir, host, port));
  let now = Date.now();
  async function start() { service = await startManager(dir, 0, { now: () => now }); }
  await start();
  const call = (token, op, data = {}) => request(service.port, token, { op, ...data });
  const bootstrap = () => credential(service.bootstrapFile);
  async function enroll(invite, name) {
    const secret = key();
    const login = { version: 1, manager: invite.manager, kind: "login", secret };
    await call(invite, "enroll", { name, secret });
    return login;
  }
  return { call, enroll, dir, bootstrap, advance: ms => { now += ms; }, start,
    get service() { return service; } };
}

function legs({ desktop, android, ca }) {
  const params = { hostname: desktop.host, port: desktop.port, ca, fingerprint: desktop.fingerprint,
    route: desktop.route, timeoutMs: 1800 };
  return {
    phone: () => connectRelay({ ...params, role: "dial", secret: android.dialSecret }),
    desktop: () => connectRelay({ ...params, role: "offer", secret: desktop.offerSecret }),
  };
}

test("managed relay isolates tenants, revokes live connections and never returns another user's credentials", async t => {
  const f = await fixture(t);
  const { call, enroll } = f;
  const first = f.bootstrap();
  await assert.rejects(startManager(f.dir, 0));
  const admin = await enroll(first, "Owner");
  assert.equal(fs.existsSync(f.service.bootstrapFile), false);
  await assert.rejects(enroll(first, "Replay"), /denied/);
  const invitation = (await call(admin, "invite")).invite;
  const a = await enroll(invitation, "A");
  await assert.rejects(enroll(invitation, "Replay"), /denied/);
  const b = await enroll((await call(admin, "invite")).invite, "B");
  await assert.rejects(call(a, "invite"), /denied/);
  const pin = key();
  const make = (login, label) => call(login, "add", { label, pin });
  const profile = await make(a, "Private A");
  const other = await make(b, "Private B");
  assert.equal(profile.android.desktopPin, pin);
  assert.notEqual(profile.desktop.offerSecret, profile.android.dialSecret);
  assert.deepEqual(Object.keys(profile).sort(), ["android", "ca", "desktop"]);
  const mine = await call(a, "list");
  assert.equal(mine.routes.length, 1);
  assert.equal(mine.routes[0].id, profile.desktop.route);
  assert.ok(!mine.members && !mine.invites);
  const summary = await call(admin, "list");
  assert.equal(summary.routes.length, 0);
  assert.equal(summary.members.length, 2);
  assert.ok(!JSON.stringify(summary).includes("Private A"));
  assert.ok(!JSON.stringify(mine).includes("Private B"));
  assert.ok(!JSON.stringify(mine).includes(other.desktop.route));
  const member = summary.members.find(m => m.name === "A");
  await assert.rejects(call(b, "disable", { id: member.id }), /denied/);
  await assert.rejects(call(b, "remove", { id: profile.desktop.route }), /denied/);
  const connect = async config => {
    const pair = legs(config);
    return Promise.all([pair.desktop(), pair.phone()]);
  };
  const [pc, phone] = await connect(profile);
  const [bPc, bPhone] = await connect(other);
  assert.equal((await call(a, "list")).routes[0].active, 1);
  const closed = Promise.all([pc, phone].map(socket => once(socket, "close", { signal: AbortSignal.timeout(2500) })));
  await call(admin, "disable", { id: member.id });
  await closed;
  await assert.rejects(call(a, "list"), /denied/);
  await assert.rejects(legs(profile).phone(), /403/);
  const reply = once(bPhone, "data", { signal: AbortSignal.timeout(2000) });
  bPc.write("isolated answer");
  assert.equal((await reply)[0].toString(), "isolated answer");
  bPhone.destroy(); bPc.destroy();
  await f.service.close();
  const database = fs.readFileSync(path.join(f.dir, "manager.sqlite"));
  for (const secret of [first.secret, admin.secret, invitation.secret, a.secret, b.secret, pin, "isolated answer",
    profile.android.dialSecret, profile.desktop.offerSecret, other.android.dialSecret, other.desktop.offerSecret]) {
    assert.ok(!database.includes(secret));
  }
  await f.start();
  assert.equal(f.service.bootstrapFile, null);
  await assert.rejects(call(a, "list"), /denied/);
  await assert.rejects(legs(profile).phone(), /403/);
  assert.equal((await call(b, "list")).routes.length, 1);
  const sockets = await connect(other);
  await call(b, "remove", { id: other.desktop.route });
  for (const socket of sockets) socket.destroy();
  await assert.rejects(legs(other).phone(), /403/);
  assert.equal((await call(b, "list")).routes.length, 0);
});

test("bootstrap and invitations expire, cancellation and concurrent single use survive restart", async t => {
  const f = await fixture(t);
  const first = f.bootstrap();
  f.advance(600000);
  await assert.rejects(f.enroll(first, "Expired"), /denied/);
  await f.service.close();
  await f.start();
  await assert.rejects(f.enroll(first, "Expired"), /denied/);
  const admin = await f.enroll(f.bootstrap(), "管理者");
  const expired = (await f.call(admin, "invite")).invite;
  f.advance(900000);
  await assert.rejects(f.enroll(expired, "Expired"), /denied/);
  assert.deepEqual((await f.call(admin, "list")).invites, []);
  const cancel = await f.call(admin, "invite");
  await f.call(admin, "cancel", { id: cancel.id });
  await assert.rejects(f.enroll(cancel.invite, "Cancelled"), /denied/);
  const concurrent = (await f.call(admin, "invite")).invite;
  const attempts = await Promise.allSettled(["A", "B"].map(name => f.enroll(concurrent, name)));
  assert.equal(attempts.filter(result => result.status === "fulfilled").length, 1);
  await f.service.close();
  await f.start();
  await assert.rejects(f.enroll(concurrent, "Replay"), /denied/);
  assert.equal((await f.call(admin, "list")).members.length, 1);
});

test("loopback management rejects forged origins, oversized input, invalid roles and excess attempts", async t => {
  const f = await fixture(t);
  const admin = await f.enroll(f.bootstrap(), "Owner");
  const url = "http://127.0.0.1:" + f.service.port;
  const headers = { "Content-Type": "application/json", "X-Clawd-Manager": admin.manager, Authorization: "Bearer " + admin.secret };
  const post = (origin, body) => fetch(url + "/api", { method: "POST", headers: { ...headers, origin }, body });
  assert.equal((await post("https://untrusted.invalid", '{"op":"list"}')).status, 403);
  assert.equal((await post(url, "x".repeat(9000))).status, 413);
  assert.equal((await post(url, '{"op":"list","role":"admin"}')).status, 400);
  const response = await post(url, '{"op":"list"}');
  assert.equal(response.headers.get("cache-control"), "no-store");
  assert.equal(response.headers.get("access-control-allow-origin"), null);
  assert.equal(response.status, 200);
  const pending = await f.call(admin, "invite");
  await assert.rejects(f.call({ ...admin, manager: key().slice(0, 32) }, "list"), /denied/);
  for (let i = 0; i < 12; i++) {
    await assert.rejects(f.call({ ...admin, secret: key() }, "list"), /denied|limited/);
  }
  await assert.rejects(f.call({ ...admin, secret: key() }, "list"), /limited/);
  await f.call(admin, "cancel", { id: pending.id });
  await assert.rejects(f.call(admin, "invite"), /limited/);
  f.advance(61000);
  assert.equal((await f.call(admin, "list")).invites.length, 0);
});

test("local administration serves only fixed resources without secrets, cross-site access or caches", async t => {
  const f = await fixture(t);
  const origin = "http://127.0.0.1:" + f.service.port;
  const page = await fetch(origin);
  assert.equal(page.status, 200);
  assert.match(page.headers.get("content-security-policy"), /frame-ancestors 'none'/);
  assert.match(page.headers.get("content-security-policy"), /script-src 'self'/);
  assert.equal(page.headers.get("cache-control"), "no-store");
  assert.equal(page.headers.get("x-frame-options"), "DENY");
  const html = await page.text();
  assert.ok(html.includes(f.bootstrap().manager) && !html.includes(f.bootstrap().secret));
  for (const uri of ["/manager.sqlite", "/manager.json", "/relay.key", "/console.js?x=1", "/api",
    "/lucide/../../manager.js", "/%2e%2e%2fmanager.js", "/" + path.basename(f.service.bootstrapFile)]) {
    assert.equal((await fetch(origin + uri)).status, 404);
  }
  for (const uri of ["/console.js", "/console.css", "/icon.png", "/icons/monitor.svg"]) {
    const asset = await fetch(origin + uri);
    assert.equal(asset.status, 200);
    assert.equal(asset.headers.get("cache-control"), "no-store");
  }
  const raw = await new Promise((resolve, reject) => {
    const socket = net.createConnection(f.service.port, host, () =>
      socket.end("GET / HTTP/1.1\r\nHost: untrusted.invalid\r\nConnection: close\r\n\r\n"));
    let text = "";
    socket.on("data", data => { text += data; }).on("end", () => resolve(text)).on("error", reject);
  });
  assert.match(raw, /^HTTP\/1\.1 403/);
});

test("corrupt revocation state stops the managed relay and blocks further startup", async t => {
  const f = await fixture(t);
  fs.writeFileSync(path.join(f.dir, "revocations", "bad"), "invalid");
  const stopped = await Promise.race([f.service.done, delay(2500, "timeout", { ref: false })]);
  assert.equal(stopped, "fault");
  await assert.rejects(f.start());
});

test("command line enrollment and shared endpoint files work without exposing invitation or login material", async t => {
  const f = await fixture(t);
  const base = path.dirname(f.dir);
  const run = async (...args) => {
    const { stdout, stderr } = await promisify(execFile)(process.execPath, [
      path.join(__dirname, "../relay/manage-client.js"), String(f.service.port), ...args,
    ], { timeout: 10000 });
    assert.doesNotMatch(stdout + stderr, /secret|private key|inviteKey|Bearer/i);
    return stdout;
  };
  const profile = name => path.join(base, name);
  const admin = profile("admin.json"), invite = profile("invite.json"), member = profile("member.json");
  const token = f.bootstrap();
  const result = await run("enroll", f.service.bootstrapFile, "Admin", admin);
  assert.ok(!result.includes(token.secret) && !result.includes(credential(admin).secret));
  await run("invite", admin, invite);
  await run("enroll", invite, "User", member);
  await assert.rejects(run("enroll", invite, "User", admin));
  const pin = key();
  await run("add", member, "Computer", pin, profile("device"));
  const pc = require("../relay/desktop-config").readDesktopRelay(profile("device/desktop.json"));
  const phone = require("../relay/desktop-config").readPhoneRelay(profile("device/android.json"));
  assert.equal(pin, phone.desktopPin);
  const [a, b] = await Promise.all([
    connectRelay({ ...pc, role: "offer" }),
    connectRelay({ ...pc, role: "dial", secret: phone.dialSecret }),
  ]);
  const snapshot = JSON.parse(await run("list", member));
  assert.equal(snapshot.routes[0].active, 1);
  await run("remove", member, pc.route);
  assert.equal(JSON.parse(await run("list", member)).routes.length, 0);
  a.destroy(); b.destroy();
  const status = JSON.parse(await run("list", admin));
  await run("disable", admin, status.members[0].id);
  await assert.rejects(run("list", member));
});

test("missing account files, ledger replacement and configuration rollback cannot revive a withdrawn route", async t => {
  const f = await fixture(t);
  const db = path.join(f.dir, "manager.sqlite");
  const identity = path.join(f.dir, "revocations/identity");
  const admin = await f.enroll(f.bootstrap(), "Admin");
  const profiles = await f.call(admin, "add", { label: "Computer", pin: key() });
  await f.service.close();
  const before = fs.readFileSync(db);
  await f.start();
  await f.call(admin, "remove", { id: profiles.desktop.route });
  await f.service.close();
  fs.writeFileSync(db, before);
  await f.start();
  await assert.rejects(legs(profiles).phone(), /403/);
  assert.equal((await f.call(admin, "list")).routes.length, 0);
  await f.service.close();
  const original = fs.readFileSync(identity);
  fs.writeFileSync(identity, key().slice(0, 32));
  await assert.rejects(f.start());
  fs.writeFileSync(identity, original);
  fs.unlinkSync(db);
  await assert.rejects(f.start());
  assert.ok(!fs.existsSync(db));
});
