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

test("renew and activate preserve current account state while each owner refreshes only their own route", async t => {
  const f = await fixture(t);
  const local = (...names) => path.join(path.dirname(f.dir), ...names);
  const run = async (name, ...args) => {
    const { stdout, stderr } = await promisify(execFile)(process.execPath, [path.join(__dirname, "../relay", name + ".js"), ...args],
      { timeout: 15000 });
    assert.doesNotMatch(stdout + stderr, /secret|private key|inviteKey|Bearer/i);
    return stdout;
  };
  const cert = async (op, ...args) => JSON.parse(await run("manager", op, f.dir, ...args));
  const client = (...args) => run("manage-client", String(f.service.port), ...args);
  const owner = await f.enroll(f.bootstrap(), "Owner");
  const invitation = (await f.call(owner, "invite")).invite;
  const user = await f.enroll(invitation, "User");
  fs.writeFileSync(local("owner.json"), JSON.stringify(owner));
  fs.writeFileSync(local("user.json"), JSON.stringify(user));
  const old = (await cert("status")).current;
  assert.equal(old.status, "valid");
  const pin = key();
  const load = dir => ({
    desktop: JSON.parse(fs.readFileSync(local(dir, "desktop.json"))),
    android: JSON.parse(fs.readFileSync(local(dir, "android.json"))),
    ca: fs.readFileSync(local(dir, "desktop-ca.pem"), "utf8"),
  });
  const refresh = (name, src, dest) => client("refresh", local(name + ".json"), local(src, "desktop.json"),
    local(src, "android.json"), local(dest));
  const check = async profile => {
    const pair = legs(profile);
    const [pc, phone] = await Promise.all([pair.desktop(), pair.phone()]);
    try {
      const signal = AbortSignal.timeout(2000);
      const result = Promise.all([once(pc, "data", { signal }), once(phone, "data", { signal })]);
      pc.write("desktop"); phone.write("phone");
      const [[a], [b]] = await result;
      assert.equal(a.toString(), "phone");
      assert.equal(b.toString(), "desktop");
    } finally { pc.destroy(); phone.destroy(); }
  };
  for (const name of ["owner", "user"]) {
    await client("add", local(name + ".json"), name, pin, local(name));
    await check(load(name));
  }
  await assert.rejects(cert("renew"));
  await assert.rejects(cert("renew-if-due"));
  assert.deepEqual((await cert("status")).current, old);
  await f.service.close();
  assert.deepEqual(await cert("renew-if-due"), { renewed: false, current: old });
  const next = await cert("renew");
  assert.equal(next.previous, old.fingerprint);
  assert.notEqual(next.current.fingerprint, old.fingerprint);
  assert.deepEqual((await cert("status")).available, [old]);
  await assert.rejects(cert("activate", key()));
  await assert.rejects(cert("activate", "../relay"));
  await f.start();
  await assert.rejects(refresh("owner", "user", "wrong"));
  assert.equal(fs.existsSync(local("wrong")), false);
  await assert.rejects(client("refresh", local("user.json"), local("user", "desktop.json"),
    local("owner", "android.json"), local("mismatch")));
  const invalid = { ...load("user").android, dialSecret: key() };
  fs.writeFileSync(local("invalid.json"), JSON.stringify(invalid));
  await assert.rejects(client("refresh", local("user.json"), local("user", "desktop.json"),
    local("invalid.json"), local("mismatch")));
  assert.equal(fs.existsSync(local("mismatch")), false);
  for (const name of ["owner", "user"]) {
    const original = load(name);
    await assert.rejects(legs(original).phone());
    await refresh(name, name, name + "-new");
    const updated = load(name + "-new");
    assert.deepEqual(updated.desktop, { ...original.desktop, fingerprint: next.current.fingerprint });
    assert.deepEqual(updated.android, { ...original.android, fingerprint: next.current.fingerprint });
    await check(updated);
    await assert.rejects(refresh(name, name, name + "-new"));
    assert.deepEqual(original, load(name));
  }
  await f.call(user, "remove", { id: load("user").desktop.route });
  await assert.rejects(refresh("user", "user", "withdrawn"));
  await f.call(owner, "disable", { id: (await f.call(owner, "list")).members[0].id });
  await f.service.close();
  assert.deepEqual((await cert("activate", old.fingerprint)).current, old);
  await f.start();
  await check(load("owner"));
  await assert.rejects(legs(load("user")).phone(), /403/);
  await assert.rejects(f.call(user, "list"), /denied/);
  await assert.rejects(f.enroll(invitation, "replay"), /denied/);
  await assert.rejects(legs(load("owner-new")).phone());
  await f.service.close();
  assert.deepEqual((await cert("activate", next.current.fingerprint)).current, next.current);
});

test("scheduled maintenance rejects clock skew, renews a due certificate once and keeps owner access", async t => {
  const { forge } = require("../plugins/android/lan-deps");
  const f = await fixture(t);
  const owner = await f.enroll(f.bootstrap(), "Owner");
  await f.service.close();
  const run = (...args) => promisify(execFile)(process.execPath,
    [require.resolve("../relay/manager"), args[0], f.dir, ...args.slice(1)], { timeout: 10000 });
  const file = path.join(f.dir, "relay.pem");
  const cert = forge.pki.certificateFromPem(fs.readFileSync(file, "utf8"));
  const secret = forge.pki.privateKeyFromPem(fs.readFileSync(path.join(f.dir, "relay.key"), "utf8"));
  const write = days => {
    cert.validity.notBefore = new Date(Date.now() + days * 86400000);
    cert.validity.notAfter = new Date(Date.now() + 13 * 86400000);
    cert.sign(secret, forge.md.sha256.create());
    fs.writeFileSync(file, forge.pki.certificateToPem(cert));
  };
  write(1);
  await assert.rejects(run("renew-if-due"));
  write(-1);
  await assert.rejects(run("serve-renew", "65536"));
  const old = JSON.parse((await run("status")).stdout).current;
  assert.equal(old.status, "due");
  const probe = net.createServer().listen(0, host);
  await once(probe, "listening");
  const port = probe.address().port;
  await new Promise(resolve => probe.close(resolve));
  const child = require("node:child_process").spawn(process.execPath,
    [require.resolve("../relay/manager"), "serve-renew", f.dir, String(port)], { windowsHide: true });
  const exited = once(child, "exit");
  let output = "";
  try {
    const signal = AbortSignal.timeout(10000);
    while (!output.includes("Management on")) {
      const data = await Promise.race([once(child.stdout, "data", { signal }), exited]);
      assert.ok(Buffer.isBuffer(data[0]), "manager exited before listening");
      output += data[0];
    }
    const active = await request(port, owner, { op: "list" });
    assert.equal(active.fingerprint, JSON.parse(output.split("\n")[0]).current.fingerprint);
  } finally {
    child.kill();
    await exited;
  }
  const next = JSON.parse(output.split("\n")[0]);
  assert.equal(next.renewed, true);
  assert.equal(next.previous, old.fingerprint);
  assert.equal(next.current.status, "valid");
  assert.deepEqual(JSON.parse((await run("renew-if-due")).stdout), { renewed: false, current: next.current });
  await f.start();
  assert.equal((await f.call(owner, "list")).fingerprint, next.current.fingerprint);
});

test("managed renewal recovers from expiry and refuses wrong keys, mismatched identity or expired rollback", async t => {
  const { rotateCertificate, certificateStatus } = require("../relay/managed-cert");
  const { forge } = require("../plugins/android/lan-deps");
  const f = await fixture(t);
  const admin = await f.enroll(f.bootstrap(), "Owner");
  await f.service.close();
  const file = name => path.join(f.dir, name);
  const original = fs.readFileSync(file("manager.json"));
  const key = forge.pki.privateKeyFromPem(fs.readFileSync(file("relay.key"), "utf8"));
  const cert = forge.pki.certificateFromPem(fs.readFileSync(file("relay.pem"), "utf8"));
  cert.validity.notBefore = new Date(Date.now() - 91 * 86400000);
  cert.validity.notAfter = new Date(Date.now() - 86400000);
  cert.sign(key, forge.md.sha256.create());
  fs.writeFileSync(file("relay.pem"), forge.pki.certificateToPem(cert));
  const old = certificateStatus(f.dir).current;
  assert.equal(old.status, "expired");
  await assert.rejects(f.start());
  const identity = fs.readFileSync(file("revocations/identity"));
  fs.writeFileSync(file("revocations/identity"), "0".repeat(32));
  await assert.rejects(rotateCertificate(f.dir));
  assert.deepEqual(fs.readFileSync(file("manager.json")), original);
  fs.writeFileSync(file("revocations/identity"), identity);
  const next = await rotateCertificate(f.dir, undefined, { ifDue: true });
  assert.equal(next.renewed, true);
  assert.equal(next.current.status, "valid");
  await assert.rejects(rotateCertificate(f.dir, old.fingerprint), /Inactive/);
  await f.start();
  assert.equal((await f.call(admin, "list")).fingerprint, next.current.fingerprint);
  await f.service.close();
  const fresh = fs.readFileSync(file("manager.json"));
  fs.copyFileSync(file("relay.key"), file(JSON.parse(fresh).tls.keyFile));
  await assert.rejects(f.start());
  await assert.rejects(rotateCertificate(f.dir));
  assert.deepEqual(fs.readFileSync(file("manager.json")), fresh);
});

test("encrypted recovery intersects old accounts and routes with the latest permissions and drops all invitations", async t => {
  const f = await fixture(t);
  const file = (...names) => path.join(path.dirname(f.dir), ...names);
  const run = async (...args) => {
    const { stdout, stderr } = await promisify(execFile)(process.execPath, [
      path.join(__dirname, "../relay/managed-recovery.js"), ...args,
    ], { timeout: 10000 });
    assert.doesNotMatch(stdout + stderr, /secret|private key|inviteKey|Bearer|test operator/i);
    return JSON.parse(stdout);
  };
  const admin = await f.enroll(f.bootstrap(), "test operator");
  const member = await f.enroll((await f.call(admin, "invite")).invite, "test user");
  const invite = (await f.call(admin, "invite")).invite;
  const add = (login, label) => f.call(login, "add", { label, pin: key() });
  const kept = await add(admin, "kept");
  const removed = await add(admin, "removed");
  const disabled = await add(member, "disabled");
  const files = [file("archive"), file("recovery.key")];
  const backup = () => run("backup", f.dir, file("initial"), ...files);
  await assert.rejects(backup());
  assert.ok(files.every(p => !fs.existsSync(p)));
  await f.service.close();
  const old = await backup();
  assert.equal(old.active, 2);
  assert.equal(old.routes, 3);
  const raw = fs.readFileSync(files[0]);
  for (const value of [admin.secret, member.secret, invite.secret, "test operator", kept.desktop.offerSecret,
    removed.android.dialSecret, "BEGIN RSA PRIVATE KEY"]) assert.ok(!raw.includes(value));
  await assert.rejects(backup());
  await f.start();
  await f.call(admin, "remove", { id: removed.desktop.route });
  await f.call(admin, "disable", { id: (await f.call(admin, "list")).members[0].id });
  const late = await add(admin, "after archive");
  await f.service.close();
  const now = await run("checkpoint", f.dir, file("latest"));
  assert.equal(now.active, 1);
  assert.equal(now.routes, 2);
  assert.equal(now.withdrawals, 2);
  const current = [...files, file("latest"), now.checksum];
  assert.deepEqual(await run("check", ...current),
    { active: 1, routes: 1, withdrawals: 2, missingAccounts: 0, missingRoutes: 1 });
  await assert.rejects(run("check", ...files, file("initial"), now.checksum));
  await assert.rejects(run("check", ...files, file("latest"), old.checksum));
  const other = file("other");
  initManager(other, host, kept.desktop.port);
  const second = await startManager(other, 0);
  try {
    await request(second.port, credential(second.bootstrapFile), { op: "enroll", name: "Other", secret: key() });
  } finally { await second.close(); }
  const unrelated = await run("checkpoint", other, file("unrelated"));
  await assert.rejects(run("check", ...files, file("unrelated"), unrelated.checksum));
  await require("../relay/managed-cert").rotateCertificate(f.dir);
  const renewed = await run("checkpoint", f.dir, file("renewed"));
  await assert.rejects(run("check", ...files, file("renewed"), renewed.checksum));
  await require("../relay/managed-cert").rotateCertificate(f.dir, kept.android.fingerprint);
  fs.cpSync(file("latest"), file("damaged"), { recursive: true });
  fs.appendFileSync(file("damaged", "permissions.json"), " ");
  await assert.rejects(run("check", ...files, file("damaged"), now.checksum));
  fs.writeFileSync(file("bad-key"), randomBytes(32));
  await assert.rejects(run("restore", files[0], file("bad-key"), file("latest"), now.checksum, file("bad")));
  fs.writeFileSync(file("bad-archive"), raw.subarray(0, raw.length - 1));
  await assert.rejects(run("restore", file("bad-archive"), files[1], file("latest"), now.checksum, file("bad")));
  assert.equal(fs.existsSync(file("bad")), false);
  fs.renameSync(f.dir, file("lost"));
  const restored = file("restored");
  assert.equal((await run("restore", ...current, restored)).active, 1);
  await assert.rejects(run("restore", ...current, restored));
  const service = await startManager(restored, 0);
  t.after(() => service.close());
  try {
    assert.equal(service.bootstrapFile, null);
    const list = await request(service.port, admin, { op: "list" });
    assert.equal(list.routes.length, 1);
    assert.equal(list.routes[0].id, kept.desktop.route);
    assert.equal(list.members[0].disabled, true);
    assert.deepEqual(list.invites, []);
    await assert.rejects(request(service.port, member, { op: "list" }), /denied/);
    await assert.rejects(request(service.port, invite, { op: "enroll", name: "Expired", secret: key() }), /denied/);
    for (const profile of [removed, disabled, late]) await assert.rejects(legs(profile).phone(), /403/);
    const [pc, phone] = await Promise.all([legs(kept).desktop(), legs(kept).phone()]);
    try {
      const signal = AbortSignal.timeout(2000);
      const pair = Promise.all([once(pc, "data", { signal }), once(phone, "data", { signal })]);
      pc.write("check"); phone.write("restored");
      const [[a], [b]] = await pair;
      assert.equal(a.toString(), "restored");
      assert.equal(b.toString(), "check");
    } finally { pc.destroy(); phone.destroy(); }
  } finally { await service.close(); }
});
