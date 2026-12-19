"use strict";

const { DatabaseSync } = require("node:sqlite");
const { createHash, randomBytes } = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const { readState, revoke } = require("./revocations");
const { routeProfiles } = require("./provision");

const random = n => randomBytes(n).toString("hex");
const hex = (value, n) => typeof value === "string" && value.length === n && /^[a-f0-9]+$/.test(value);
const hash = (kind, secret) => createHash("sha256").update(kind + ":" + secret).digest("hex");
const label = text => typeof text === "string" && text.length > 0 && text.length <= 40 &&
  text.trim() === text && text.isWellFormed() && !/[\p{Cc}\p{Cf}]/u.test(text);
const database = dir => path.join(dir, "manager.sqlite");
const credential = (manager, kind, secret) => ({ version: 1, manager, kind, secret });

class ActionError extends Error {}
function check(value, message = "invalid") {
  if (!value) throw new ActionError(message);
}

function initializeAccounts(dir, identity) {
  const file = database(dir);
  fs.closeSync(fs.openSync(file, "wx", 0o600));
  const db = new DatabaseSync(file);
  try {
    db.exec("CREATE TABLE service(identity TEXT PRIMARY KEY) STRICT;" +
      "CREATE TABLE accounts(id TEXT PRIMARY KEY, name TEXT NOT NULL, admin INTEGER NOT NULL CHECK(admin IN (0,1)), " +
      "login TEXT UNIQUE, created INTEGER NOT NULL) STRICT;" +
      "CREATE UNIQUE INDEX owner ON accounts(admin) WHERE admin=1;" +
      "CREATE TABLE invitations(id TEXT PRIMARY KEY, digest TEXT NOT NULL UNIQUE, expires INTEGER NOT NULL) STRICT;" +
      "CREATE TABLE routes(id TEXT PRIMARY KEY, owner TEXT NOT NULL REFERENCES accounts(id), " +
      "label TEXT NOT NULL, offerDigest TEXT NOT NULL UNIQUE, dialDigest TEXT NOT NULL UNIQUE) STRICT;");
    db.prepare("INSERT INTO service VALUES (?)").run(identity);
  } finally { db.close(); }
}

function openAccounts(dir, config, { reconcile = true } = {}) {
  const file = database(dir);
  if (!fs.lstatSync(file).isFile()) throw Error("Invalid account store");
  const db = new DatabaseSync(file);
  try {
    // Keep the exclusive lock for the service lifetime. A second process must not serve stale grants.
    db.exec("PRAGMA trusted_schema=OFF; PRAGMA locking_mode=EXCLUSIVE; PRAGMA synchronous=FULL; BEGIN EXCLUSIVE; COMMIT;");
    const identities = db.prepare("SELECT identity FROM service").all();
    if (identities.length !== 1 || identities[0].identity !== config.revocations.identity ||
        db.prepare("PRAGMA quick_check").get().quick_check !== "ok" || db.prepare("PRAGMA foreign_key_check").get()) {
      throw Error("Inconsistent account store");
    }
    const { blocked } = readState(config.revocations);
    for (const row of db.prepare("SELECT id,offerDigest,dialDigest FROM routes").all()) {
      if (Object.values(row).some(value => blocked.has(value))) {
        if (!reconcile) throw Error("Pending route withdrawal");
        db.prepare("DELETE FROM routes WHERE id=?").run(row.id);
      } else config.routes.push(row);
    }
    if (db.prepare("SELECT 1 FROM routes JOIN accounts ON owner=accounts.id WHERE login IS NULL").get() ||
        (db.prepare("SELECT 1 FROM accounts").get() &&
          !db.prepare("SELECT 1 FROM accounts WHERE admin=1 AND login IS NOT NULL").get())) {
      throw Error("Invalid ownership");
    }
    return db;
  } catch (error) {
    db.close();
    throw error;
  }
}

function createAccounts({ dir, config, db, relay, leaf, now }) {
  const identity = config.revocations.identity;
  let initial, bootstrapFile = null;
  if (!db.prepare("SELECT 1 FROM accounts").get()) {
    const secret = random(32);
    initial = { digest: hash("invite", secret), expires: now() + 600000 };
    bootstrapFile = path.join(dir, "admin-" + random(8) + ".json");
    fs.writeFileSync(bootstrapFile, JSON.stringify(credential(identity, "invite", secret)),
      { flag: "wx", mode: 0o600, flush: true });
  }
  function clearInitial() {
    if (!initial) return;
    initial = null;
    fs.rmSync(bootstrapFile, { force: true });
  }
  function sweep() {
    const time = now();
    if (initial && initial.expires <= time) clearInitial();
    db.prepare("DELETE FROM invitations WHERE expires<=?").run(time);
    for (const row of config.routes.slice()) {
      if (!relay.stats(row.id)) forget(row.id);
    }
  }
  function forget(id) {
    db.prepare("DELETE FROM routes WHERE id=?").run(id);
    config.routes = config.routes.filter(row => row.id !== id);
  }
  function remove(id) {
    // Publish irrevocable denial before changing the database or releasing the request.
    revoke(config, id);
    relay.revoke(id);
    forget(id);
  }
  function enroll(token, { name, secret }) {
    check(label(name) && hex(secret, 64) && secret !== token);
    const digest = hash("invite", token);
    const owner = Boolean(initial && initial.digest === digest && initial.expires > now());
    const login = hash("login", secret);
    check(!db.prepare("SELECT 1 FROM accounts WHERE login=?").get(login), "denied");
    db.exec("BEGIN IMMEDIATE");
    try {
      if (!owner) {
        check(db.prepare("DELETE FROM invitations WHERE digest=? AND expires>?").run(digest, now()).changes, "denied");
      }
      check(db.prepare("SELECT count(*) n FROM accounts").get().n < 256, "capacity");
      db.prepare("INSERT INTO accounts VALUES (?,?,?,?,?)").run(random(16), name, Number(owner), login, now());
      db.exec("COMMIT");
    } catch (error) {
      db.exec("ROLLBACK");
      throw error;
    }
    if (owner) clearInitial();
    return { admin: owner };
  }
  function list(user) {
    const routes = db.prepare("SELECT id,label FROM routes WHERE owner=? ORDER BY rowid").all(user.id)
      .map(row => ({ ...row, ...relay.stats(row.id) }));
    const { host, port } = config.listen;
    const result = { id: user.id, name: user.name, admin: !!user.admin, host, port, routes, canRefresh: true,
      fingerprint: leaf.fingerprint256.replaceAll(":", "").toLowerCase(), expires: Date.parse(leaf.validTo) };
    if (user.admin) {
      result.invites = db.prepare("SELECT id,expires FROM invitations ORDER BY expires").all();
      result.members = db.prepare("SELECT a.id,a.name,a.login IS NULL AS disabled,a.created,count(r.id) AS devices " +
        "FROM accounts a LEFT JOIN routes r ON r.owner=a.id WHERE a.admin=0 GROUP BY a.id ORDER BY a.created,a.id").all()
        .map(row => ({ ...row, disabled: Boolean(row.disabled) }));
    }
    return result;
  }
  function canWithdraw(token, op) {
    if (!hex(token, 64) || !["disable", "remove", "cancel"].includes(op)) return false;
    const user = db.prepare("SELECT admin FROM accounts WHERE login=?").get(hash("login", token));
    return Boolean(user && (user.admin || op === "remove"));
  }
  function dispatch(token, input) {
    check(hex(token, 64), "denied");
    check(input && typeof input === "object" && !Array.isArray(input));
    const { op, id } = input;
    const fields = (...keys) => check(Object.keys(input).length === keys.length + 1 && keys.every(k => Object.hasOwn(input, k)));
    sweep();
    if (op === "enroll") {
      fields("name", "secret");
      return enroll(token, input);
    }
    const user = db.prepare("SELECT id,name,admin FROM accounts WHERE login=?").get(hash("login", token));
    check(user, "denied");
    if (op === "list") { fields(); return list(user); }
    if (op === "refresh") {
      fields("id", "offerDigest", "dialDigest");
      check(hex(id, 32) && hex(input.offerDigest, 64) && hex(input.dialDigest, 64));
      const route = db.prepare("SELECT 1 FROM routes WHERE owner=? AND id=? AND offerDigest=? AND dialDigest=?")
        .get(user.id, id, input.offerDigest, input.dialDigest);
      check(route && relay.stats(id), "denied");
      return { ...config.listen, id, ca: leaf.toString(), fingerprint: leaf.fingerprint256.replaceAll(":", "").toLowerCase() };
    }
    if (op === "add") {
      fields("label", "pin");
      check(label(input.label) && hex(input.pin, 64));
      check(config.routes.length < 32 && db.prepare("SELECT count(*) n FROM routes WHERE owner=?").get(user.id).n < 8, "capacity");
      const files = routeProfiles(config, { ...config.listen, desktopPin: input.pin }, relay, leaf, leaf.toString());
      const { id: route, offerDigest, dialDigest } = config.routes.at(-1);
      db.prepare("INSERT INTO routes VALUES (?,?,?,?,?)").run(route, user.id, input.label, offerDigest, dialDigest);
      return { desktop: JSON.parse(files.get("desktop.json")), android: JSON.parse(files.get("android.json")),
        ca: files.get("desktop-ca.pem") };
    }
    if (op === "remove") {
      fields("id");
      check(hex(id, 32) && db.prepare("SELECT 1 FROM routes WHERE id=? AND owner=?").get(id, user.id), "denied");
      remove(id);
      return {};
    }
    check(user.admin, "denied");
    if (op === "invite") {
      fields();
      check(db.prepare("SELECT count(*) n FROM invitations").get().n < 32, "capacity");
      const secret = random(32), id = random(16), expires = now() + 900000;
      db.prepare("INSERT INTO invitations VALUES (?,?,?)").run(id, hash("invite", secret), expires);
      return { invite: credential(identity, "invite", secret), id, expires };
    }
    if (op === "cancel") {
      fields("id");
      check(hex(id, 32) && db.prepare("DELETE FROM invitations WHERE id=?").run(id).changes, "denied");
      return {};
    }
    if (op === "disable") {
      fields("id");
      check(hex(id, 32) && db.prepare("SELECT 1 FROM accounts WHERE id=? AND admin=0 AND login IS NOT NULL").get(id), "denied");
      for (const row of db.prepare("SELECT id FROM routes WHERE owner=?").all(id)) remove(row.id);
      db.prepare("UPDATE accounts SET login=NULL WHERE id=?").run(id);
      return {};
    }
    throw new ActionError("invalid");
  }
  return { bootstrapFile, sweep, dispatch, clearInitial, canWithdraw };
}

module.exports = { initializeAccounts, openAccounts, createAccounts, ActionError };
