"use strict";

const { randomBytes } = require("node:crypto");
const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const { host } = require("./server");
const { validPort } = require("./client");
const { interfaces } = require("../host/mobile");
const { prepareRelay } = require("./self-host");
const { managedConfig, material, certificateStatus, rotateCertificate } = require("./managed-cert");
const { initializeAccounts, openAccounts, createAccounts, ActionError } = require("./accounts");
const { serveConsole } = require("./console");

function privateAddress(address) {
  return address === host || interfaces().includes(address);
}

function initManager(directory, address, port) {
  if (!privateAddress(address) || !validPort(port)) throw Error("Invalid private endpoint");
  const dir = path.resolve(directory);
  const { key, cert } = require("./private-start").certificate(address);
  const identity = randomBytes(16).toString("hex");
  const config = { version: 2, listen: { host: address, port }, routes: [],
    tls: { keyFile: "relay.key", certFile: "relay.pem" },
    revocations: { directory: path.join(dir, "revocations"), identity } };
  fs.mkdirSync(dir, { mode: 0o700 });
  fs.mkdirSync(config.revocations.directory, { mode: 0o700 });
  const write = (name, data) => fs.writeFileSync(path.join(dir, name), data, { flag: "wx", mode: 0o600, flush: true });
  write("relay.key", key);
  write("relay.pem", cert);
  write("revocations/identity", identity);
  initializeAccounts(dir, identity);
  write("manager.json", JSON.stringify(config, null, 2) + "\n");
}

function managementServer(identity, accounts, now, fault) {
  let reset = 0, attempts = 0, failures = 0;
  const control = http.createServer({ maxHeaderSize: 4096, requestTimeout: 5000, headersTimeout: 5000,
    connectionsCheckingInterval: 1000 }, async (req, res) => {
    const send = (code, data) => {
      res.writeHead(code, { "Cache-Control": "no-store", "Content-Type": "application/json; charset=utf-8",
        "X-Content-Type-Options": "nosniff", "Content-Security-Policy": "default-src 'none'", Connection: "close" });
      res.end(JSON.stringify(data));
    };
    const fail = (code, error) => send(code, { error });
    const authority = host + ":" + req.socket.localPort;
    const h = req.headers;
    if (req.socket.remoteAddress !== host || h.host !== authority) return fail(403, "denied");
    if (req.method === "GET") return serveConsole(req, res, identity);
    if (h.origin !== "http://" + authority ||
        req.method !== "POST" || req.url !== "/api" || h["x-clawd-manager"] !== identity ||
        req.headersDistinct.authorization?.length !== 1 || h["transfer-encoding"] !== undefined ||
        h["content-type"] !== "application/json") return fail(403, "denied");
    if (now() >= reset) { reset = now() + 60000; attempts = 0; failures = 0; }
    attempts++;
    const bytes = Number(h["content-length"]);
    if (!Number.isInteger(bytes) || bytes < 2 || bytes > 8192) return fail(413, "invalid");
    let input;
    try {
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const body = Buffer.concat(chunks);
      if (body.length !== bytes) throw Error();
      input = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(body));
    } catch { return fail(400, "invalid"); }
    if (!control.listening || res.destroyed) return res.destroy();
    try {
      const secret = /^Bearer ([a-f0-9]{64})$/.exec(h.authorization)?.[1];
      // Keep access reductions available after a burst of failed sign-ins.
      if ((attempts > 180 || failures >= 12) && !accounts.canWithdraw(secret, input?.op)) {
        return fail(429, "limited");
      }
      send(200, accounts.dispatch(secret, input));
    } catch (error) {
      if (!(error instanceof ActionError)) { fault(); return; }
      if (error.message === "denied") { failures++; return fail(403, "denied"); }
      fail(error.message === "capacity" ? 409 : 400, error.message);
    }
  });
  control.maxConnections = 32;
  control.setTimeout(5000, socket => socket.destroy());
  return control;
}

async function startManager(directory, port = 8444, { now = Date.now } = {}) {
  const dir = path.resolve(directory);
  const config = managedConfig(dir);
  if (port !== 0 && !validPort(port)) throw Error("Invalid management port");
  const expected = JSON.stringify(config);
  const db = openAccounts(dir, config);
  let relay, control, accounts, sweeping, closing;
  const { promise: done, resolve } = Promise.withResolvers();
  function stop(result) {
    return closing ??= (async () => {
      clearInterval(sweeping);
      const closed = control?.listening ? new Promise(finish => control.close(() => finish())) : null;
      control?.closeAllConnections();
      await Promise.all([closed, relay?.close()]);
      try { accounts?.clearInitial(); } catch { result = "fault"; }
      db.close();
      resolve(result);
    })();
  }
  const fault = () => void stop("fault");
  try {
    if (JSON.stringify(managedConfig(dir)) !== expected) throw Error("Configuration changed");
    const verified = material(dir, config);
    const prepared = prepareRelay(config, dir, Date.now(), fault);
    relay = prepared.relay;
    const { leaf } = prepared;
    if (leaf.fingerprint256 !== verified.leaf.fingerprint256) throw Error("Relay certificate mismatch");
    accounts = createAccounts({ dir, config, db, relay, leaf, now });
    control = managementServer(config.revocations.identity, accounts, now, fault);
    await new Promise((ready, reject) => {
      control.once("error", reject);
      control.listen({ host, port, exclusive: true }, () => {
        control.removeListener("error", reject);
        control.on("error", fault);
        ready();
      });
    });
    await relay.listen();
    sweeping = setInterval(() => {
      try { accounts.sweep(); } catch { fault(); }
    }, 30000).unref();
    return { port: control.address().port, bootstrapFile: accounts.bootstrapFile, done, close: () => stop("closed") };
  } catch (error) {
    await stop("fault");
    throw error;
  }
}

async function main(args) {
  const maintain = () => rotateCertificate(args[1], undefined, { ifDue: true });
  if (args.length === 2 && args[0] === "renew-if-due") {
    console.log(JSON.stringify(await maintain(), null, 2));
    return;
  }
  if (args.length === 2 && args[0] === "status") {
    console.log(JSON.stringify(certificateStatus(args[1]), null, 2));
    return;
  }
  if ((args.length === 2 && args[0] === "renew") || (args.length === 3 && args[0] === "activate")) {
    console.log(JSON.stringify(await rotateCertificate(args[1], args[2]), null, 2));
    return;
  }
  if (args.length === 4 && args[0] === "init" && /^[1-9][0-9]{0,4}$/.test(args[3])) {
    initManager(args[1], args[2], Number(args[3]));
    console.log("Managed relay initialized");
    return;
  }
  const port = Number(args[2] ?? 8444);
  if (!["serve", "serve-renew"].includes(args[0]) || ![2, 3].includes(args.length) ||
      !/^[1-9][0-9]{0,4}$/.test(args[2] ?? "8444") || !validPort(port)) {
    console.error("Usage: node companion/relay/manager.js init <new-directory> <private-ip> <relay-port> | " +
      "serve|serve-renew <directory> [management-port] | status <directory> | renew|renew-if-due <directory> | activate <directory> <fingerprint>");
    process.exitCode = 2;
    return;
  }
  if (args[0] === "serve-renew") {
    const result = await maintain();
    console.log(JSON.stringify(result));
    if (result.renewed) console.log("Certificate changed. Verify the fingerprint and refresh both endpoint profiles.");
  }
  const service = await startManager(args[1], port);
  process.once("SIGINT", service.close);
  process.once("SIGTERM", service.close);
  console.log("Management on http://127.0.0.1:" + service.port);
  if (service.bootstrapFile) console.log("First administrator invitation (10 minutes): " + path.basename(service.bootstrapFile));
  if (await service.done === "fault") throw Error();
}

if (require.main === module) main(process.argv.slice(2)).catch(() => {
  console.error("Managed relay unavailable. Check configuration, permissions, ports, TLS and revocation state.");
  process.exitCode = 1;
});
module.exports = { initManager, startManager };
