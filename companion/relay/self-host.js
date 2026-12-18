"use strict";

const { X509Certificate } = require("node:crypto");
const { isIP } = require("node:net");
const path = require("node:path");
const { createRelay } = require("./server");
const { readRegular } = require("./files");
const { guard, protect, revoke } = require("./revocations");

class ConfigurationError extends Error {}

function check(condition, category) {
  if (!condition) throw new ConfigurationError(category);
}

function fields(obj, expected) {
  return obj && typeof obj === "object" && !Array.isArray(obj) &&
    Object.keys(obj).length === expected.length && expected.every(key => Object.hasOwn(obj, key));
}

function readRelayConfig(file) {
  let config;
  try {
    config = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(readRegular(file, 64 * 1024)));
  } catch {
    throw new ConfigurationError("configuration file");
  }
  const keys = ["version", "listen", "tls", "routes"];
  if (config?.version === 2) {
    keys.push("revocations");
    check(fields(config.revocations, ["directory", "identity"]), "revocation settings");
  }
  check(fields(config, keys) && [1, 2].includes(config.version), "configuration format");
  check(fields(config.listen, ["host", "port"]) && typeof config.listen.host === "string"
    && isIP(config.listen.host) && Number.isInteger(config.listen.port) && config.listen.port >= 1
    && config.listen.port <= 65535, "listener");
  check(fields(config.tls, ["keyFile", "certFile"]) && [config.tls.keyFile, config.tls.certFile]
    .every(value => typeof value === "string" && value.length > 0 && value === value.trim()), "TLS files");
  check(Array.isArray(config.routes) && config.routes.length <= 32, "route list");
  const used = new Set();
  for (const row of config.routes) {
    check(fields(row, ["id", "offerDigest", "dialDigest"]), "route");
    for (const [value, length] of [[row.id, 32], [row.offerDigest, 64], [row.dialDigest, 64]]) {
      check(typeof value === "string" && value.length === length && /^[a-f0-9]+$/.test(value) && !used.has(value), "route");
      used.add(value);
    }
  }
  return config;
}

function prepareRelay(config, base, now = Date.now(), onFault) {
  const { host: listenHost, port: listenPort } = config.listen;
  let relay;
  let leaf;
  try {
    const key = readRegular(path.resolve(base, config.tls.keyFile), 32 * 1024);
    const cert = readRegular(path.resolve(base, config.tls.certFile), 128 * 1024);
    leaf = new X509Certificate(cert);
    check(Number.isFinite(now) && Date.parse(leaf.validFrom) <= now && now < Date.parse(leaf.validTo), "TLS date");
    relay = createRelay({ key, cert, listenHost, listenPort });
  } catch (error) {
    if (error instanceof ConfigurationError) throw error;
    throw new ConfigurationError("TLS certificate or private key");
  }
  try {
    for (const route of config.routes) {
      check(fields(route, ["id", "offerDigest", "dialDigest"]), "route");
      relay.addRoute(route.id, route);
    }
  } catch {
    throw new ConfigurationError("route");
  }
  if (config.version === 2) {
    try { relay = guard(config, relay, onFault); }
    catch { throw new ConfigurationError("revocation state"); }
  }
  return { relay, leaf };
}

function relayFromConfig(file, now = Date.now()) {
  return prepareRelay(readRelayConfig(file), path.dirname(path.resolve(file)), now).relay;
}

async function main(args) {
  const [command, file, value] = args;
  const admin = ["protect", "revoke"].includes(command);
  if (!file || !(admin ? args.length === 3 && value : args.length === 2 && ["check", "serve"].includes(command))) {
    console.error("Usage: node companion/relay/self-host.js check|serve <config.json> or protect|revoke <config.json> <new-directory|route-id>");
    process.exitCode = 2;
    return;
  }
  let relay;
  try {
    const config = readRelayConfig(file);
    const base = path.dirname(path.resolve(file));
    if (command === "revoke") {
      try { revoke(config, value); }
      catch { throw new ConfigurationError("revocation failed"); }
      console.log("Revocation recorded");
      return;
    }
    ({ relay } = prepareRelay(config, base, Date.now(), () => {
      console.error("Relay error: revocation state");
      process.exitCode = 1;
    }));
    if (command === "protect") {
      try { protect(config, base, value); }
      catch { throw new ConfigurationError("new protected directory"); }
      console.log("Protected configuration ready");
      return;
    }
    if (command === "check") {
      console.log("Relay configuration valid");
      return;
    }
    await relay.listen();
    process.once("SIGINT", stop);
    process.once("SIGTERM", stop);
    console.log("Relay listening");
  } catch (error) {
    const category = error instanceof ConfigurationError ? error.message : "listener unavailable";
    console.error("Relay error: " + category);
    process.exitCode = 1;
  }

  async function stop() {
    process.removeListener("SIGINT", stop);
    process.removeListener("SIGTERM", stop);
    await relay.close();
  }
}

if (require.main === module) void main(process.argv.slice(2));

module.exports = { readRelayConfig, prepareRelay, relayFromConfig };
