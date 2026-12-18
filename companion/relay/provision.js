"use strict";

const { randomBytes, X509Certificate } = require("node:crypto");
const fs = require("node:fs");
const { isIP } = require("node:net");
const path = require("node:path");
const { validHost, validPort } = require("./client");
const { readRegular } = require("./files");
const { digest } = require("./server");
const { readRelayConfig, prepareRelay } = require("./self-host");

class ProvisionError extends Error {}
const fingerprint = /^[0-9a-f]{64}$/;
const encode = value => JSON.stringify(value, null, 2) + "\n";
const nonemptyPath = value => typeof value === "string" && value.length > 0 && value === value.trim();

function requestFromFile(file) {
  try {
    const value = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(readRegular(file, 4096)));
    const { version, serverFile, host, port, desktopPin, caFile } = value;
    if (version !== 1 || Object.keys(value).length !== (caFile === undefined ? 5 : 6)
      || !nonemptyPath(serverFile) || !validHost(host) || !validPort(port)
      || typeof desktopPin !== "string" || !fingerprint.test(desktopPin)
      || (caFile !== undefined && !nonemptyPath(caFile))) throw new Error("Invalid settings");
    const base = path.dirname(path.resolve(file));
    return { serverFile: path.resolve(base, serverFile), host, port, desktopPin,
      caFile: caFile === undefined ? null : path.resolve(base, caFile) };
  } catch {
    throw new ProvisionError("generation settings");
  }
}

function publicCertificates(file) {
  const contents = readRegular(file, 128 * 1024).toString("utf8");
  const pattern = /-----BEGIN CERTIFICATE-----[\s\S]+?-----END CERTIFICATE-----/g;
  const blocks = contents.match(pattern) ?? [];
  if (!blocks.length || contents.replace(pattern, "").trim()) throw new Error("Invalid CA file");
  return blocks.map(block => new X509Certificate(block).toString().trim() + "\n").join("");
}

function provision(file, outputDirectory) {
  const request = requestFromFile(file);
  let config;
  let relay;
  let leaf;
  let ca;
  try {
    config = readRelayConfig(request.serverFile);
    const base = path.dirname(request.serverFile);
    ({ relay, leaf } = prepareRelay(config, base));
    config.tls = { keyFile: path.resolve(base, config.tls.keyFile), certFile: path.resolve(base, config.tls.certFile) };
    if (!(isIP(request.host) ? leaf.checkIP(request.host) : leaf.checkHost(request.host))) {
      throw new ProvisionError("relay certificate name");
    }
    ca = request.caFile && publicCertificates(request.caFile);
  } catch (error) {
    if (error instanceof ProvisionError) throw error;
    throw new ProvisionError("server TLS or route configuration");
  }
  writeProfiles(outputDirectory, routeProfiles(config, request, relay, leaf, ca));
}

function routeProfiles(config, request, relay, leaf, ca) {
  if (config.routes.length >= 32) throw new ProvisionError("route capacity");
  const route = randomBytes(16).toString("hex");
  const offerSecret = randomBytes(32).toString("hex");
  const dialSecret = randomBytes(32).toString("hex");
  const endpoint = { version: 1, host: request.host, port: request.port, route,
    fingerprint: leaf.fingerprint256.replaceAll(":", "").toLowerCase() };
  const added = { id: route, offerDigest: digest(offerSecret).toString("hex"), dialDigest: digest(dialSecret).toString("hex") };
  try { relay.addRoute(route, added); }
  catch { throw new ProvisionError("new route"); }
  config.routes.push(added);
  const files = new Map([
    ["server.json", encode(config)],
    ["desktop.json", encode({ ...endpoint, offerSecret, ...(ca ? { caFile: "desktop-ca.pem" } : {}) })],
    ["android.json", encode({ ...endpoint, dialSecret, desktopPin: request.desktopPin })],
  ]);
  if (ca) files.set("desktop-ca.pem", ca);
  return files;
}

function writeProfiles(outputDirectory, files) {
  const directory = path.resolve(outputDirectory);
  const created = [];
  try { fs.mkdirSync(directory, { mode: 0o700 }); }
  catch { throw new ProvisionError("new output directory"); }
  try {
    for (const [name, data] of files) {
      const target = path.join(directory, name);
      const fd = fs.openSync(target, "wx", 0o600);
      created.push(target);
      try { fs.writeFileSync(fd, data, "utf8"); } finally { fs.closeSync(fd); }
    }
  } catch {
    for (const target of created) {
      try { fs.unlinkSync(target); } catch { /* Another process may hold the file. */ }
    }
    try { fs.rmdirSync(directory); } catch { /* Preserve any unrelated file in the new directory. */ }
    throw new ProvisionError("output files");
  }
}

function main(args) {
  if (args.length !== 2 || args.some(value => !value)) {
    console.error("Usage: node companion/relay/provision.js <generation.json> <new-directory>");
    process.exitCode = 2;
    return;
  }
  try {
    provision(...args);
    console.log("Relay configuration files generated");
  } catch (error) {
    const category = error instanceof ProvisionError ? error.message : "generation failed";
    console.error("Relay error: " + category);
    process.exitCode = 1;
  }
}

if (require.main === module) main(process.argv.slice(2));

module.exports = { provision, routeProfiles, writeProfiles, ProvisionError };
