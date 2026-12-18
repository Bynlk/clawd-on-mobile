"use strict";

const fs = require("node:fs");
const path = require("node:path");
const tls = require("node:tls");
const { createPrivateKey, X509Certificate } = require("node:crypto");
const { readRegular } = require("./files");
const { readState } = require("./revocations");
const { readRelayConfig, prepareRelay } = require("./self-host");

const base = "/config";
const ledger = "/revocations";
const listen = { host: "0.0.0.0", port: 8443 };
const files = { keyFile: "relay.key", certFile: "relay.pem" };

function exportServer(file, directory) {
  const source = readRelayConfig(file);
  if (source.version !== 2) throw Error("Expected a protected configuration");
  const { blocked } = readState(source.revocations);
  if (!source.routes.some(route => Object.values(route).every(value => !blocked.has(value)))) {
    throw Error("No active route");
  }
  const root = path.dirname(path.resolve(file));
  const { leaf } = prepareRelay(source, root);
  const key = createPrivateKey(readRegular(path.resolve(root, source.tls.keyFile), 32768));
  const pem = readRegular(path.resolve(root, source.tls.certFile), 131072).toString("utf8");
  const chain = pem.match(/-----BEGIN CERTIFICATE-----[\s\S]*?-----END CERTIFICATE-----/g)
    ?.map(block => new X509Certificate(block));
  if (!chain?.length || !chain[0].raw.equals(leaf.raw) || !leaf.checkPrivateKey(key)) {
    throw Error("Invalid TLS files");
  }
  const server = { version: 2, listen, tls: files, routes: source.routes,
    revocations: { directory: ledger, identity: source.revocations.identity } };
  if (!directory || directory !== directory.trim()) throw Error("Invalid directory");
  try { fs.mkdirSync(directory, { mode: 0o700 }); }
  catch { throw Error("Expected a new directory"); }
  const write = (name, data) => fs.writeFileSync(path.join(directory, name), data,
    { flag: "wx", mode: 0o600, flush: true });
  write(files.keyFile, key.export({ type: "pkcs8", format: "pem" }));
  write(files.certFile, chain.join("\n") + "\n");
  write("server.json", JSON.stringify(server, null, 2) + "\n");
}

function checkHealth(port, leaf) {
  return new Promise((resolve, reject) => {
    const socket = tls.connect({
      host: "127.0.0.1", port, ca: leaf.toString(), allowPartialTrustChain: true, minVersion: "TLSv1.2",
      // The advertised hostname may be a private address. Pin the exact exported leaf on loopback.
      checkServerIdentity: (_, peer) => leaf.raw.equals(peer.raw) ? undefined : Error("Certificate changed"),
    });
    const deadline = setTimeout(() => socket.destroy(Error("Health check timed out")), 3000);
    socket.once("error", reject);
    socket.once("secureConnect", () => { socket.destroy(); resolve(); });
    socket.once("close", () => { clearTimeout(deadline); reject(Error("Closed during handshake")); });
  });
}

async function main([action, ...args]) {
  try {
    if (action === "export" && args.length === 2) {
      exportServer(...args);
      console.log("Server directory ready");
      return;
    }
    if (args.length || !["serve", "health"].includes(action)) {
      console.error("Usage: node companion/relay/container.js export <protected-server.json> <new-directory>");
      process.exitCode = 2;
      return;
    }
    const config = readRelayConfig(path.join(base, "server.json"));
    if (config.version !== 2 || config.revocations.directory !== ledger ||
        config.listen.host !== listen.host || config.listen.port !== listen.port ||
        config.tls.keyFile !== files.keyFile || config.tls.certFile !== files.certFile) throw Error();
    if (action === "health") {
      await checkHealth(listen.port, new X509Certificate(readRegular(path.join(base, files.certFile), 131072)));
      return;
    }
    const { relay } = prepareRelay(config, base, Date.now(), () => {
      console.error("Relay error: revocation state");
      process.exitCode = 1;
    });
    await relay.listen();
    const stop = () => void relay.close();
    process.once("SIGINT", stop);
    process.once("SIGTERM", stop);
    console.log("Relay listening");
  } catch {
    console.error(action === "health" ? "Relay health check failed"
      : action === "export" ? "Relay export failed" : "Relay startup failed");
    process.exitCode = 1;
  }
}

if (require.main === module) void main(process.argv.slice(2));
module.exports = { exportServer, checkHealth };
