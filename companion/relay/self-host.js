"use strict";

const { X509Certificate } = require("node:crypto");
const fs = require("node:fs");
const { isIP } = require("node:net");
const path = require("node:path");
const { createRelay } = require("./server");

class ConfigurationError extends Error {}

function check(condition, category) {
  if (!condition) throw new ConfigurationError(category);
}

function fields(obj, expected) {
  return obj && typeof obj === "object" && !Array.isArray(obj) &&
    Object.keys(obj).length === expected.length && expected.every(key => Object.hasOwn(obj, key));
}

function readRegular(file, limit) {
  const fd = fs.openSync(file, fs.constants.O_RDONLY | (fs.constants.O_NONBLOCK || 0));
  try {
    const stat = fs.fstatSync(fd);
    if (!stat.isFile() || stat.size < 1 || stat.size > limit) throw new Error("Invalid file size");
    const bytes = Buffer.alloc(limit + 1);
    let length = 0;
    while (length < bytes.length) {
      const count = fs.readSync(fd, bytes, length, bytes.length - length, null);
      if (count === 0) break;
      length += count;
    }
    if (length === 0 || length > limit) throw new Error("Invalid file size");
    return bytes.subarray(0, length);
  } finally {
    fs.closeSync(fd);
  }
}

function readConfig(file) {
  let config;
  try {
    config = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(readRegular(file, 64 * 1024)));
  } catch {
    throw new ConfigurationError("configuration file");
  }
  check(fields(config, ["version", "listen", "tls", "routes"]) && config.version === 1, "configuration format");
  check(fields(config.listen, ["host", "port"]) && typeof config.listen.host === "string"
    && isIP(config.listen.host) && Number.isInteger(config.listen.port) && config.listen.port >= 1
    && config.listen.port <= 65535, "listener");
  check(fields(config.tls, ["keyFile", "certFile"]) && [config.tls.keyFile, config.tls.certFile]
    .every(value => typeof value === "string" && value.length > 0 && value === value.trim()), "TLS files");
  check(Array.isArray(config.routes) && config.routes.length <= 32, "route list");
  return config;
}

function relayFromConfig(file, now = Date.now()) {
  const config = readConfig(file);
  const base = path.dirname(path.resolve(file));
  const { host: listenHost, port: listenPort } = config.listen;
  let relay;
  try {
    const key = readRegular(path.resolve(base, config.tls.keyFile), 32 * 1024);
    const cert = readRegular(path.resolve(base, config.tls.certFile), 128 * 1024);
    const leaf = new X509Certificate(cert);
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
  return relay;
}

async function main(args) {
  const [command, file] = args;
  if (args.length !== 2 || !["check", "serve"].includes(command) || !file) {
    console.error("Usage: node companion/relay/self-host.js check|serve <config.json>");
    process.exitCode = 2;
    return;
  }
  let relay;
  try {
    relay = relayFromConfig(file);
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

module.exports = { relayFromConfig };
