"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { X509Certificate, createPrivateKey, randomBytes } = require("node:crypto");
const { readRegular } = require("./files");
const { readRelayConfig } = require("./self-host");
const { readState } = require("./revocations");
const { openAccounts } = require("./accounts");
const { host, createRelay } = require("./server");
const { interfaces } = require("../host/mobile");
const { routeProfiles } = require("./provision");

const fingerprint = leaf => leaf.fingerprint256.replaceAll(":", "").toLowerCase();
const validName = /^relay(?:-([a-f0-9]{64}))?\.pem$/;
const pair = stem => ({ keyFile: stem + ".key", certFile: stem + ".pem" });

function regular(dir, name, limit) {
  const file = path.join(dir, name);
  if (!fs.lstatSync(file).isFile()) throw Error("Invalid managed file");
  return readRegular(file, limit);
}

function managedConfig(dir) {
  const file = path.join(dir, "manager.json");
  if (!fs.lstatSync(file).isFile()) throw Error("Invalid configuration");
  const config = readRelayConfig(file);
  const { keyFile, certFile } = config.tls;
  if (config.version !== 2 || config.routes.length || config.revocations.directory !== path.join(dir, "revocations") ||
      !validName.test(certFile) || keyFile !== certFile.slice(0, -4) + ".key" ||
      (config.listen.host !== host && !interfaces().includes(config.listen.host))) throw Error("Invalid managed configuration");
  return config;
}

function material(dir, { tls, listen }) {
  const cert = regular(dir, tls.certFile, 131072);
  const key = regular(dir, tls.keyFile, 32768);
  const leaf = new X509Certificate(cert);
  const expected = validName.exec(tls.certFile)[1];
  const id = fingerprint(leaf);
  if ((expected && expected !== id) || !leaf.checkIP(listen.host) || leaf.subject !== leaf.issuer ||
      !leaf.verify(leaf.publicKey) || !leaf.checkPrivateKey(createPrivateKey(key))) throw Error("Invalid managed certificate");
  return { key, cert, leaf, id };
}

function describe({ leaf, id }, now = Date.now()) {
  const expires = Date.parse(leaf.validTo);
  const status = now < Date.parse(leaf.validFrom) ? "not yet valid" : now >= expires ? "expired" :
    expires - now <= 14 * 86400000 ? "due" : "valid";
  return { fingerprint: id, expires, status };
}

function certificateStatus(directory) {
  const dir = path.resolve(directory);
  const config = managedConfig(dir);
  const current = describe(material(dir, config));
  const available = [];
  for (const file of fs.readdirSync(dir)) {
    if (!validName.test(file) || file === config.tls.certFile) continue;
    try {
      const other = material(dir, { ...config, tls: pair(file.slice(0, -4)) });
      available.push(describe(other));
    } catch { /* A partial write is never a rollback candidate. */ }
  }
  return { current, available };
}

async function verifyCandidate(address, candidate) {
  const { key, cert, leaf } = candidate;
  if (!["valid", "due"].includes(describe(candidate).status)) throw Error("Inactive certificate");
  const relay = createRelay({ key, cert, listenHost: address, listenPort: 0 });
  try {
    const port = await relay.listen();
    const files = routeProfiles({ routes: [] }, { host: address, port, desktopPin: randomBytes(32).toString("hex") },
      relay, leaf, leaf.toString());
    await require("./private-start").probe(files);
  } finally { await relay.close(); }
}

function write(dir, name, data) {
  fs.writeFileSync(path.join(dir, name), data, { flag: "wx", mode: 0o600, flush: true });
}

async function rotateCertificate(directory, target, { ifDue = false } = {}) {
  const dir = path.resolve(directory);
  const config = managedConfig(dir);
  // Keep the account-store lock until the single configuration switch is complete.
  const db = openAccounts(dir, { ...config, routes: [] });
  try {
    const checkCurrent = () => {
      if (JSON.stringify(managedConfig(dir)) !== JSON.stringify(config)) throw Error("Configuration changed");
      readState(config.revocations);
    };
    checkCurrent();
    const previous = material(dir, config);
    if (ifDue) {
      const current = describe(previous);
      if (target !== undefined || current.status === "not yet valid") throw Error("Check certificate and clock");
      if (current.status === "valid") return { renewed: false, current };
    }
    let tls;
    if (target === undefined) {
      const { key, cert } = require("./private-start").certificate(config.listen.host);
      tls = pair("relay-" + fingerprint(new X509Certificate(cert)));
      write(dir, tls.keyFile, key);
      write(dir, tls.certFile, cert);
    } else {
      if (typeof target !== "string" || !/^[a-f0-9]{64}$/.test(target) || target === previous.id) throw Error("Invalid version");
      tls = pair("relay-" + target);
      if (!fs.existsSync(path.join(dir, tls.certFile))) tls = pair("relay");
    }
    const next = { ...config, tls };
    const candidate = material(dir, next);
    if (target !== undefined && candidate.id !== target) throw Error("Unknown version");
    await verifyCandidate(config.listen.host, candidate);
    checkCurrent();
    if (material(dir, next).id !== candidate.id || material(dir, config).id !== previous.id) throw Error("Certificate changed");
    const tmp = ".manager-" + randomBytes(16).toString("hex") + ".tmp";
    write(dir, tmp, JSON.stringify(next, null, 2) + "\n");
    fs.renameSync(path.join(dir, tmp), path.join(dir, "manager.json"));
    return { ...(ifDue ? { renewed: true } : {}), previous: previous.id, current: describe(candidate) };
  } finally { db.close(); }
}

module.exports = { managedConfig, material, certificateStatus, rotateCertificate };
