"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { createHash } = require("node:crypto");
const { readRegular } = require("./files");
const { readState } = require("./revocations");
const { readRelayConfig, prepareRelay } = require("./self-host");

function check(condition) {
  if (!condition) throw Error("Invalid revocation backup");
}

function snapshot(settings) {
  const { entries } = readState(settings);
  const names = [...entries.keys()].sort();
  const checksum = createHash("sha256").update(JSON.stringify([1, settings.identity, names])).digest("hex");
  return { checksum, count: names.length, names };
}

function info({ checksum, count }) { return { checksum, count }; }

function inspect(directory, expected) {
  const source = path.resolve(directory);
  check(fs.lstatSync(source).isDirectory());
  const file = path.join(source, "identity");
  check(fs.lstatSync(file).isFile());
  const settings = { directory: source, identity: readRegular(file, 32).toString("utf8") };
  const result = snapshot(settings);
  check(result.checksum === expected && fs.readdirSync(source).length === result.count + 1);
  return { settings, result };
}

function ensureOutside(source, destination) {
  const root = fs.realpathSync.native(source);
  const parent = fs.realpathSync.native(path.dirname(destination));
  const relative = path.relative(root, parent);
  check(relative === ".." || relative.startsWith(".." + path.sep) || path.isAbsolute(relative));
}

function writeNew(directory, name, bytes) {
  fs.writeFileSync(path.join(directory, name), bytes, { flag: "wx", mode: 0o600, flush: true });
}

function copyLedger(settings, output, expected) {
  const source = settings.directory;
  const directory = path.resolve(output);
  const before = snapshot(settings);
  if (expected !== undefined) check(expected === before.checksum);
  ensureOutside(source, directory);
  fs.mkdirSync(directory, { mode: 0o700 });
  for (const name of before.names) {
    const file = path.join(source, name);
    check(fs.lstatSync(file).isFile());
    writeNew(directory, name, readRegular(file, 512));
  }
  writeNew(directory, "identity", settings.identity);
  const { result } = inspect(directory, before.checksum);
  check(snapshot(settings).checksum === before.checksum);
  return info(result);
}

function backup(file, destination) {
  const config = readRelayConfig(file);
  check(config.version === 2);
  return copyLedger(config.revocations, destination);
}

function verify(directory, expected, file) {
  const { result } = inspect(directory, expected);
  if (file !== undefined) {
    const config = readRelayConfig(file);
    check(config.version === 2 && snapshot(config.revocations).checksum === expected);
  }
  return info(result);
}

function existing(settings, result) {
  let stat;
  try { stat = fs.lstatSync(settings.directory); }
  catch (error) {
    if (error.code === "ENOENT") return false;
    throw error;
  }
  check(stat.isDirectory());
  const known = new Set(result.names);
  check(snapshot(settings).names.every(name => known.has(name)));
  return true;
}

async function recover(file, directory, expected, destination) {
  const base = path.dirname(path.resolve(file));
  const config = readRelayConfig(file);
  check(config.version === 2 && config.routes.length > 0);
  const { settings, result } = inspect(directory, expected);
  const root = path.resolve(destination);
  check(settings.identity === config.revocations.identity && path.isAbsolute(config.revocations.directory) &&
    path.relative(config.revocations.directory, root) !== "");
  const present = existing(config.revocations, result);
  ensureOutside(settings.directory, root);
  if (present) ensureOutside(config.revocations.directory, root);
  fs.mkdirSync(root, { mode: 0o700 });
  const ledger = path.join(root, "revocations");
  copyLedger(settings, ledger, expected);
  const restored = { ...config, revocations: { ...config.revocations, directory: ledger },
    tls: { keyFile: path.resolve(base, config.tls.keyFile), certFile: path.resolve(base, config.tls.certFile) } };
  const { relay } = prepareRelay(restored, root);
  await relay.close();
  check(existing(config.revocations, result) === present);
  check(snapshot(restored.revocations).checksum === expected);
  writeNew(root, "server.json", JSON.stringify(restored, null, 2) + "\n");
  return info(result);
}

async function main([op, ...args]) {
  if (args.every(value => value && value === value.trim())) {
    if (op === "backup" && args.length === 2) return backup(...args);
    if (op === "verify" && [2, 3].includes(args.length)) return verify(...args);
    if (op === "recover" && args.length === 4) return recover(...args);
  }
  console.error("Usage: node companion/relay/ledger-backup.js backup <config> <new-directory> | " +
    "verify <copy> <checksum> [config] | recover <server.json> <copy> <checksum> <new-directory>");
  process.exitCode = 2;
}

if (require.main === module) main(process.argv.slice(2)).then(summary => {
  if (summary) console.log(JSON.stringify(summary));
}).catch(() => {
  console.error("Revocation backup unavailable. Check the latest checksum, identity, permissions and new directory.");
  process.exitCode = 1;
});

module.exports = { snapshot, inspect, copyLedger, backup, verify, recover, ensureOutside };
