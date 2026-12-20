"use strict";

const { X509Certificate, createPrivateKey } = require("node:crypto");
const path = require("node:path");
const { readRegular } = require("./files");
const { interfaces } = require("../host/mobile");
const { createRelay, digest, host } = require("./server");
const { readRelayConfig } = require("./self-host");
const { readState } = require("./revocations");
const { readDesktopRelay } = require("./desktop-config");
const { writeProfiles, routeProfiles, ProvisionError } = require("./provision");
const { certificate, probe } = require("./private-start");

const day = 86_400_000;
const fingerprint = cert => cert.fingerprint256.replaceAll(":", "").toLowerCase();
const encode = value => JSON.stringify(value, null, 2) + "\n";

function inspectCertificate(file, now = Date.now()) {
  const config = readRelayConfig(file);
  const cert = new X509Certificate(readRegular(path.resolve(path.dirname(file), config.tls.certFile), 131072));
  return describe(cert, now);
}

function describe(cert, now) {
  const expires = Date.parse(cert.validTo);
  const days = Math.max(0, Math.floor((expires - now) / day));
  const status = now < Date.parse(cert.validFrom) ? "not yet valid"
    : expires <= now ? "expired" : expires - now <= day * 14 ? "due" : "valid";
  return { status, days, expires, fingerprint: fingerprint(cert) };
}

function checkRoute(config) {
  if (config.routes.length !== 1) throw new ProvisionError("expected one private route");
  if (config.version !== 2) return;
  const { blocked } = readState(config.revocations);
  if (Object.values(config.routes[0]).some(value => blocked.has(value))) throw new ProvisionError("route revoked");
}

function checkSource(file, config, address) {
  try {
    const base = path.dirname(file);
    const cert = new X509Certificate(readRegular(path.resolve(base, config.tls.certFile), 131072));
    const key = createPrivateKey(readRegular(path.resolve(base, config.tls.keyFile), 32768));
    if (!cert.checkPrivateKey(key) || !cert.checkIP(address) || cert.subject !== cert.issuer || !cert.verify(cert.publicKey)) {
      throw Error();
    }
    return cert;
  } catch { throw new ProvisionError("private certificate or key"); }
}

function checkProfiles(config, cert, directory) {
  try {
    const desktop = readDesktopRelay(path.join(directory, "desktop.json"));
    const phone = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(readRegular(path.join(directory, "android.json"), 4096)));
    const { host, port } = config.listen;
    const [route] = config.routes;
    if (desktop.hostname !== host || desktop.port !== port || desktop.route !== route.id ||
      desktop.fingerprint !== fingerprint(cert) || !desktop.ca || fingerprint(new X509Certificate(desktop.ca)) !== desktop.fingerprint ||
      digest(desktop.secret).toString("hex") !== route.offerDigest ||
      phone.version !== 1 || Object.keys(phone).length !== 7 || phone.host !== host || phone.port !== port ||
      phone.route !== route.id || phone.fingerprint !== desktop.fingerprint ||
      ![phone.desktopPin, phone.dialSecret].every(value => typeof value === "string" && /^[a-f0-9]{64}$/.test(value)) ||
      digest(phone.dialSecret).toString("hex") !== route.dialDigest) throw Error();
    return { offerSecret: desktop.secret, dialSecret: phone.dialSecret, desktopPin: phone.desktopPin };
  } catch { throw new ProvisionError("mismatched endpoint profiles"); }
}

async function renew(file, directory, output, { ifDue = false } = {}) {
  const config = readRelayConfig(file);
  checkRoute(config);
  const { host: address, port } = config.listen;
  if (address !== host && !interfaces().includes(address)) throw new ProvisionError("local private IPv4 required");
  const original = checkSource(file, config, address);
  const { offerSecret, dialSecret, desktopPin } = checkProfiles(config, original, directory);
  if (ifDue) {
    const { status, expires, fingerprint } = describe(original, Date.now());
    if (status === "not yet valid") throw new ProvisionError("check certificate and clock");
    if (status === "valid") return { staged: false, expires, fingerprint };
  }
  const tls = certificate(address);
  const leaf = new X509Certificate(tls.cert);
  const relay = createRelay({ ...tls, listenHost: address, listenPort: 0 });
  try {
    const temporary = await relay.listen();
    const test = routeProfiles({ routes: [] }, { host: address, port: temporary, desktopPin }, relay, leaf, tls.cert);
    await probe(test);
  } catch { throw new ProvisionError("new certificate probe failed"); }
  finally { await relay.close(); }

  checkRoute(config);
  const server = { ...config, tls: { keyFile: "relay.key", certFile: "relay.pem" } };
  const endpoint = { version: 1, host: address, port, fingerprint: fingerprint(leaf), route: config.routes[0].id };
  writeProfiles(output, new Map([
    ["server.json", encode(server)], ["relay.key", tls.key], ["relay.pem", tls.cert],
    ["desktop.json", encode({ ...endpoint, offerSecret, caFile: "desktop-ca.pem" })],
    ["desktop-ca.pem", tls.cert], ["android.json", encode({ ...endpoint, dialSecret, desktopPin })],
  ]));
  return { ...(ifDue ? { staged: true } : {}), expires: Date.parse(leaf.validTo), fingerprint: endpoint.fingerprint };
}

async function main(args) {
  const [command, file, profiles, output] = args;
  const ifDue = command === "renew-if-due";
  if (!(command === "status" && args.length === 2 || (command === "renew" || ifDue) && args.length === 4) ||
      args.some(arg => !arg || arg !== arg.trim())) {
    console.error("Usage: node companion/relay/renew.js status <server.json> or renew|renew-if-due <server.json> <original-profiles> <new-directory>");
    process.exitCode = 2;
    return;
  }
  try {
    const info = command === "status" ? inspectCertificate(file) : await renew(file, profiles, output, { ifDue });
    if (ifDue) {
      console.log(JSON.stringify(info));
      return;
    }
    console.log("SHA-256 " + info.fingerprint + "\nExpires " + new Date(info.expires).toISOString());
    if (command === "status") {
      console.log("Certificate " + info.status + " (" + info.days + " full days left)");
      if (info.status !== "valid") process.exitCode = 3;
    } else console.log("Renewal ready. Check the new fingerprint and import both endpoint profiles.");
  } catch (error) {
    console.error("Relay error: " + (error instanceof ProvisionError ? error.message : "certificate or server configuration"));
    process.exitCode = 1;
  }
}

if (require.main === module) void main(process.argv.slice(2));
module.exports = { inspectCertificate, renew };
