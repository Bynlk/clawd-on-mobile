"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { createHash, randomBytes } = require("node:crypto");
const { readRegular } = require("./files");

const hex = (value, size) => typeof value === "string" && value.length === size && /^[0-9a-f]+$/.test(value);
const random = () => randomBytes(16).toString("hex");
const filename = bytes => createHash("sha256").update(bytes).digest("hex") + ".json";

function ensure(ok) {
  if (!ok) throw Error("Invalid revocation state");
}

function protect(config, base, destination) {
  ensure(config.version === 1 && destination && destination === destination.trim());
  const root = path.resolve(destination);
  const directory = path.join(root, "revocations");
  const identity = random();
  fs.mkdirSync(root, { mode: 0o700 });
  fs.mkdirSync(directory, { mode: 0o700 });
  const exclusive = { flag: "wx", mode: 0o600, flush: true };
  fs.writeFileSync(path.join(directory, "identity"), identity, exclusive);
  const tls = { keyFile: path.resolve(base, config.tls.keyFile), certFile: path.resolve(base, config.tls.certFile) };
  const protectedConfig = { ...config, version: 2, tls, revocations: { directory, identity } };
  fs.writeFileSync(path.join(root, "server.json"), JSON.stringify(protectedConfig, null, 2) + "\n", exclusive);
}

function readState({ directory, identity }, previous = new Map()) {
  ensure(hex(identity, 32) && path.isAbsolute(directory) && fs.lstatSync(directory).isDirectory());
  const idFile = path.join(directory, "identity");
  ensure(fs.lstatSync(idFile).isFile() && readRegular(idFile, 32).toString("utf8") === identity);
  const entries = new Map();
  const blocked = new Set();
  for (const name of fs.readdirSync(directory)) {
    if (name === "identity" || /^pending-[0-9a-f]{32}$/.test(name)) continue;
    ensure(/^[0-9a-f]{64}\.json$/.test(name));
    const file = path.join(directory, name);
    const stat = fs.lstatSync(file, { bigint: true });
    ensure(stat.isFile());
    const stamp = [stat.dev, stat.ino, stat.size, stat.mtimeNs, stat.ctimeNs].join("-");
    let record = previous.get(name);
    if (record?.stamp !== stamp) {
      const bytes = readRegular(file, 512);
      ensure(filename(bytes) === name);
      const row = JSON.parse(bytes);
      ensure(Object.keys(row).length === 4 && row.identity === identity && hex(row.id, 32)
        && hex(row.offerDigest, 64) && hex(row.dialDigest, 64));
      record = { stamp, row };
    }
    entries.set(name, record);
    blocked.add(record.row.id).add(record.row.offerDigest).add(record.row.dialDigest);
  }
  for (const name of previous.keys()) ensure(entries.has(name));
  return { entries, blocked };
}

function revoke(config, id) {
  const route = config.routes.find(row => row.id === id);
  ensure(config.version === 2 && route && hex(id, 32));
  const { directory, identity } = config.revocations;
  const record = JSON.stringify({ identity, id, offerDigest: route.offerDigest, dialDigest: route.dialDigest });
  const name = filename(record);
  if (readState(config.revocations).entries.has(name)) return;
  const pending = path.join(directory, "pending-" + random());
  fs.writeFileSync(pending, record, { flag: "wx", mode: 0o600, flush: true });
  try {
    // Hard-link publication is atomic and cannot replace a concurrent revocation.
    try { fs.linkSync(pending, path.join(directory, name)); }
    catch (error) { if (error.code !== "EEXIST") throw error; }
    ensure(readState(config.revocations).entries.has(name));
    if (process.platform !== "win32") {
      const fd = fs.openSync(directory, "r");
      try { fs.fsyncSync(fd); } finally { fs.closeSync(fd); }
    }
  } finally { fs.unlinkSync(pending); }
}

function guard(config, relay, onFault = () => {}) {
  let previous, timer, closing;
  function refresh() {
    const { entries, blocked } = readState(config.revocations, previous);
    previous = entries;
    for (const row of config.routes) {
      if (blocked.has(row.id) || blocked.has(row.offerDigest) || blocked.has(row.dialDigest)) relay.revoke(row.id);
    }
  }
  refresh();
  function close() {
    clearInterval(timer);
    return closing ??= relay.close();
  }
  async function listen() {
    refresh();
    const port = await relay.listen();
    timer = setInterval(() => {
      try { refresh(); }
      catch { void close().then(onFault); }
    }, 500).unref();
    return port;
  }
  return { ...relay, listen, close };
}

module.exports = { guard, protect, revoke, readState };
