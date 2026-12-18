"use strict";

const { generateKeyPairSync, randomBytes, X509Certificate } = require("node:crypto");
const { once } = require("node:events");
const { interfaces } = require("../host/mobile");
const { forge } = require("../plugins/android/lan-deps");
const { createRelay, host } = require("./server");
const { connectRelay, validPort } = require("./client");
const { routeProfiles, writeProfiles, ProvisionError } = require("./provision");

function certificate(address) {
  const { publicKey, privateKey: key } = generateKeyPairSync("rsa", { modulusLength: 2048,
    publicKeyEncoding: { type: "spki", format: "pem" }, privateKeyEncoding: { type: "pkcs1", format: "pem" } });
  const cert = forge.pki.createCertificate();
  cert.publicKey = forge.pki.publicKeyFromPem(publicKey);
  cert.serialNumber = "01" + randomBytes(15).toString("hex");
  cert.validity.notBefore = new Date(Date.now() - 60_000);
  cert.validity.notAfter = new Date(Date.now() + 90 * 86_400_000);
  const names = [{ name: "commonName", value: address }];
  cert.setSubject(names);
  cert.setIssuer(names);
  cert.setExtensions([
    { name: "basicConstraints", cA: false },
    { name: "keyUsage", digitalSignature: true, keyEncipherment: true },
    { name: "extKeyUsage", serverAuth: true },
    { name: "subjectAltName", altNames: [{ type: 7, ip: address }] },
  ]);
  cert.sign(forge.pki.privateKeyFromPem(key), forge.md.sha256.create());
  return { key, cert: forge.pki.certificateToPem(cert) };
}

// Probe only the fresh, unpublished route. No user traffic is sent.
async function probe(files) {
  const desktop = JSON.parse(files.get("desktop.json"));
  const phone = JSON.parse(files.get("android.json"));
  const endpoint = { hostname: desktop.host, port: desktop.port, fingerprint: desktop.fingerprint,
    route: desktop.route, ca: files.get("desktop-ca.pem"), timeoutMs: 4000 };
  const [a, b] = await Promise.all([
    connectRelay({ ...endpoint, role: "offer", secret: desktop.offerSecret }),
    connectRelay({ ...endpoint, role: "dial", secret: phone.dialSecret }),
  ]);
  try {
    const signal = AbortSignal.timeout(2000);
    const received = Promise.all([once(a, "data", { signal }), once(b, "data", { signal })]);
    a.write("a");
    b.write("b");
    const [[offer], [dial]] = await received;
    if (offer.toString() !== "b" || dial.toString() !== "a") throw new Error();
  } finally {
    a.destroy();
    b.destroy();
  }
}

async function startPrivate(address, port, desktopPin, directory) {
  if (address !== host && !interfaces().includes(address)) throw new ProvisionError("select a local private IPv4 address");
  if (!validPort(port)) throw new ProvisionError("invalid port");
  if (typeof desktopPin !== "string" || !/^[0-9a-f]{64}$/.test(desktopPin)) throw new ProvisionError("desktop fingerprint");
  if (!directory || typeof directory !== "string" || directory !== directory.trim()) throw new ProvisionError("new directory");
  const tls = certificate(address);
  const leaf = new X509Certificate(tls.cert);
  if (!leaf.checkIP(address)) throw new ProvisionError("relay certificate name");
  const relay = createRelay({ ...tls, listenHost: address, listenPort: port });
  try {
    const config = { version: 1, listen: { host: address, port },
      tls: { keyFile: "relay.key", certFile: "relay.pem" }, routes: [] };
    const files = routeProfiles(config, { host: address, port, desktopPin }, relay, leaf, tls.cert);
    files.set("relay.key", tls.key);
    files.set("relay.pem", tls.cert);
    try { await relay.listen(); }
    catch (error) {
      throw new ProvisionError(error.code === "EADDRINUSE" ? "port in use, choose a different port" : "listener unavailable");
    }
    try { await probe(files); }
    catch { throw new ProvisionError("TLS or route check failed"); }
    writeProfiles(directory, files);
    return { relay, port, expires: Date.parse(leaf.validTo), fingerprint: leaf.fingerprint256.replaceAll(":", "").toLowerCase() };
  } catch (error) {
    await relay.close();
    throw error;
  }
}

async function main(args) {
  const [address, port, desktopPin, directory] = args;
  if (args.length !== 4 || !/^[1-9][0-9]{0,4}$/.test(port)) {
    console.error("Usage: node companion/relay/private-start.js <private-ip> <port> <desktop-pin> <new-directory>");
    process.exitCode = 2;
    return;
  }
  try {
    const { relay, expires, fingerprint } = await startPrivate(address, Number(port), desktopPin, directory);
    process.once("SIGTERM", stop);
    process.once("SIGINT", stop);
    console.log("Private relay ready " + address + ":" + port);
    console.log("SHA-256 " + fingerprint + "\nExpires " + new Date(expires).toISOString());
    console.log("Desktop: desktop.json + desktop-ca.pem\nPhone: android.json\nStop: Ctrl+C");
    async function stop() {
      process.removeListener("SIGINT", stop);
      process.removeListener("SIGTERM", stop);
      await relay.close();
    }
  } catch (error) {
    console.error("Relay error: " + (error instanceof ProvisionError ? error.message : "private setup failed"));
    process.exitCode = 1;
  }
}

if (require.main === module) void main(process.argv.slice(2));
module.exports = { startPrivate, certificate, probe };
