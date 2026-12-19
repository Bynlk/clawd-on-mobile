"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { createCipheriv, createDecipheriv, createHash, randomBytes } = require("node:crypto");
const { DatabaseSync } = require("node:sqlite");
const { readRegular } = require("./files");
const { managedConfig, material } = require("./managed-cert");
const { initializeAccounts, openAccounts } = require("./accounts");
const { copyLedger, inspect, snapshot, ensureOutside } = require("./ledger-backup");
const { readState } = require("./revocations");
const { prepareRelay } = require("./self-host");

const encode = value => Buffer.from(JSON.stringify(value), "utf8");
const digest = value => createHash("sha256").update(value).digest("hex");
const accountStamp = a => digest(encode([a.id, a.login, a.admin]));
const routeStamp = r => digest(encode([r.id, r.owner, r.offerDigest, r.dialDigest]));
const label = Buffer.from("Clawd managed relay backup v1", "ascii");
const exclusive = { flag: "wx", mode: 0o600, flush: true };
const hash = stamp => typeof stamp === "string" && /^[a-f0-9]{64}$/.test(stamp);

function check(condition) {
  if (!condition) throw Error("Inconsistent managed backup");
}

function read(file, limit) {
  check(fs.lstatSync(file).isFile());
  return readRegular(file, limit);
}

function seal(data, key) {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  cipher.setAAD(label);
  const ciphertext = Buffer.concat([cipher.update(encode(data)), cipher.final()]);
  return Buffer.concat([label, iv, cipher.getAuthTag(), ciphertext]);
}

function unseal(file, keyFile) {
  const key = read(keyFile, 32);
  const bytes = read(file, 1024 * 1024);
  const offset = label.length;
  check(key.length === 32 && bytes.length > offset + 28 && bytes.subarray(0, offset).equals(label));
  const decipher = createDecipheriv("aes-256-gcm", key, bytes.subarray(offset, offset + 12));
  decipher.setAAD(label);
  decipher.setAuthTag(bytes.subarray(offset + 12, offset + 28));
  const data = Buffer.concat([decipher.update(bytes.subarray(offset + 28)), decipher.final()]);
  return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(data));
}

function readPolicy(directory, checksum) {
  check(hash(checksum) && fs.lstatSync(directory).isDirectory());
  const raw = read(path.join(directory, "permissions.json"), 65536);
  check(digest(raw) === checksum);
  const policy = JSON.parse(raw);
  const { settings, result } = inspect(path.join(directory, "revocations"), policy.ledger);
  check(policy.version === 1 && policy.identity === settings.identity && hash(policy.fingerprint));
  for (const [entries, limit] of [[policy.active, 256], [policy.routes, 32]]) {
    check(Array.isArray(entries) && entries.length <= limit && entries.every(hash) && new Set(entries).size === entries.length);
  }
  return { policy, settings, result };
}

function exportState(directory, destination, archive, keyFile) {
  const dir = path.resolve(directory);
  const out = path.resolve(destination);
  const full = archive !== undefined;
  check(full === (keyFile !== undefined));
  const targets = (full ? [out, archive, keyFile] : [out]).map(file => path.resolve(file));
  check(new Set(targets).size === targets.length);
  for (const target of targets) {
    ensureOutside(dir, target);
    check(!fs.existsSync(target));
  }
  const config = managedConfig(dir);
  const db = openAccounts(dir, { ...config, routes: [] }, { reconcile: false });
  try {
    const cert = material(dir, config);
    const accounts = db.prepare("SELECT id, name, admin, login, created FROM accounts ORDER BY id").all();
    const routes = db.prepare("SELECT id, owner, label, offerDigest, dialDigest FROM routes ORDER BY id").all();
    const active = accounts.filter(row => row.login !== null);
    check(active.some(a => a.admin === 1) && accounts.length <= 256 && routes.length <= 32);
    const state = readState(config.revocations);
    check(routes.every(r => ![r.id, r.offerDigest, r.dialDigest].some(value => state.blocked.has(value))));
    fs.mkdirSync(out, { mode: 0o700 });
    const ledger = copyLedger(config.revocations, path.join(out, "revocations"));
    const common = { version: 1, identity: config.revocations.identity, fingerprint: cert.id, listen: config.listen };
    const policy = encode({ ...common, active: active.map(accountStamp), routes: routes.map(routeStamp), ledger: ledger.checksum });
    const checksum = digest(policy);
    if (full) {
      const data = { ...common, accounts, routes, key: cert.key.toString("utf8"), cert: cert.leaf.toString() };
      const key = randomBytes(32);
      fs.writeFileSync(keyFile, key, exclusive);
      fs.writeFileSync(archive, seal(data, key), exclusive);
      check(encode(unseal(archive, keyFile)).equals(encode(data)));
    }
    fs.writeFileSync(path.join(out, "permissions.json"), policy, exclusive);
    readPolicy(out, checksum);
    check(snapshot(config.revocations).checksum === ledger.checksum &&
      JSON.stringify(managedConfig(dir)) === JSON.stringify(config) && material(dir, config).id === cert.id);
    return { checksum, active: active.length, routes: routes.length, withdrawals: ledger.count };
  } finally { db.close(); }
}

function recoveryPlan(archive, key, directory, checksum) {
  const { settings, policy, result } = readPolicy(directory, checksum);
  const data = unseal(archive, key);
  check(data.version === 1 && data.identity === settings.identity && data.fingerprint === policy.fingerprint &&
    data.listen.host === policy.listen.host && data.listen.port === policy.listen.port);
  const { blocked } = readState(settings);
  const accounts = data.accounts.map(row => policy.active.includes(accountStamp(row)) ? row : { ...row, login: null });
  const active = new Set(accounts.filter(a => a.login !== null).map(a => a.id));
  check(accounts.some(row => row.admin === 1 && active.has(row.id)));
  const routes = data.routes.filter(row => active.has(row.owner) && policy.routes.includes(routeStamp(row)) &&
    ![row.id, row.offerDigest, row.dialDigest].some(value => blocked.has(value)));
  check(routes.length <= policy.routes.length && active.size <= policy.active.length);
  return { data, settings, accounts, routes, ledger: result.checksum,
    summary: { active: active.size, routes: routes.length, withdrawals: result.count,
      missingAccounts: policy.active.length - active.size, missingRoutes: policy.routes.length - routes.length } };
}

function restoreDatabase(dir, identity, accounts, routes) {
  initializeAccounts(dir, identity);
  const db = new DatabaseSync(path.join(dir, "manager.sqlite"));
  try {
    db.exec("PRAGMA synchronous=FULL; BEGIN EXCLUSIVE");
    const add = db.prepare("INSERT INTO accounts VALUES (?,?,?,?,?)");
    for (const row of accounts) add.run(row.id, row.name, row.admin, row.login, row.created);
    const route = db.prepare("INSERT INTO routes VALUES (?,?,?,?,?)");
    for (const row of routes) route.run(row.id, row.owner, row.label, row.offerDigest, row.dialDigest);
    db.exec("COMMIT");
  } finally { db.close(); }
}

async function restore(archive, key, directory, checksum, destination) {
  const { data, settings, accounts, routes, summary, ledger } = recoveryPlan(archive, key, directory, checksum);
  const dir = path.resolve(destination);
  ensureOutside(directory, dir);
  fs.mkdirSync(dir, { mode: 0o700 });
  const config = { version: 2, listen: data.listen, routes: [], tls: { keyFile: "relay.key", certFile: "relay.pem" },
    revocations: { directory: path.join(dir, "revocations"), identity: data.identity } };
  copyLedger(settings, config.revocations.directory, ledger);
  fs.writeFileSync(path.join(dir, "relay.key"), data.key, exclusive);
  fs.writeFileSync(path.join(dir, "relay.pem"), data.cert, exclusive);
  const verified = material(dir, config);
  check(verified.id === data.fingerprint);
  restoreDatabase(dir, data.identity, accounts, routes);
  const live = { ...config, routes: [] };
  const db = openAccounts(dir, live);
  try {
    check(live.routes.length === routes.length);
    // Verify the stored key and routes offline even if the operator must renew before serving.
    const { relay } = prepareRelay(live, dir, Date.parse(verified.leaf.validFrom));
    await relay.close();
    readPolicy(directory, checksum);
    check(snapshot(config.revocations).checksum === ledger);
    fs.writeFileSync(path.join(dir, "manager.json"), JSON.stringify(config, null, 2) + "\n", exclusive);
    check(JSON.stringify(managedConfig(dir)) === JSON.stringify(config));
    return { ...summary, expires: Date.parse(verified.leaf.validTo) };
  } finally { db.close(); }
}

async function main([op, ...args]) {
  if (args.every(arg => arg && arg === arg.trim())) {
    if (op === "backup" && args.length === 4) return exportState(...args);
    if (op === "checkpoint" && args.length === 2) return exportState(...args);
    if (op === "check" && args.length === 4) return recoveryPlan(...args).summary;
    if (op === "restore" && args.length === 5) return restore(...args);
  }
  console.error("Usage: node companion/relay/managed-recovery.js backup <service> <new-checkpoint> <archive> <key-file> | " +
    "checkpoint <service> <new-checkpoint> | check <archive> <key-file> <checkpoint> <checksum> | " +
    "restore <archive> <key-file> <checkpoint> <checksum> <new-service>");
  process.exitCode = 2;
}

if (require.main === module) main(process.argv.slice(2)).then(summary => {
  if (summary) console.log(JSON.stringify(summary));
}).catch(() => {
  console.error("Recovery failed. Check service shutdown, identity, archive, key, latest permissions and unused output paths.");
  process.exitCode = 1;
});
