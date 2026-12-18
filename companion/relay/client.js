"use strict";

const https = require("node:https");
const net = require("node:net");
const tls = require("node:tls");
const { createHash } = require("node:crypto");
const { bridge, host, protocol } = require("./server");

const validPort = port => Number.isInteger(port) && port > 0 && port <= 65535;
const label = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/i;
const validHost = value => typeof value === "string" && value.length <= 253 && !value.includes("%") &&
  (net.isIP(value) || value.split(".").every(part => label.test(part)));

function connectRelay({ hostname = host, port, ca, fingerprint, route, role, secret, signal, timeoutMs = 20_000 }) {
  if (!validHost(hostname) || !validPort(port) || (!ca && !fingerprint)
    || (fingerprint !== undefined && (typeof fingerprint !== "string" || !/^[0-9a-f]{64}$/.test(fingerprint)))
    || typeof route !== "string" || !/^[0-9a-f]{32}$/.test(route)
    || !["offer", "dial"].includes(role) || typeof secret !== "string" || !/^[0-9a-f]{64}$/.test(secret)
    || !Number.isSafeInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > 60_000) {
    return Promise.reject(new TypeError("Invalid relay endpoint"));
  }
  return new Promise((resolve, reject) => {
    const request = https.request({ hostname, port, ca, agent: false, signal, rejectUnauthorized: true, minVersion: "TLSv1.2",
      // Electron's BoringSSL needs an explicit trust anchor for a pinned self-signed leaf.
      allowPartialTrustChain: Boolean(ca && fingerprint),
      checkServerIdentity(name, cert) {
        const error = tls.checkServerIdentity(name, cert);
        if (error) return error;
        if (fingerprint && createHash("sha256").update(cert.raw).digest("hex") !== fingerprint) {
          return new Error("Relay certificate changed");
        }
      },
      path: `/v1/${role}/${route}`, headers: { Connection: "Upgrade", Upgrade: protocol,
        Authorization: `Bearer ${secret}` } });
    const timeout = setTimeout(() => request.destroy(new Error("Relay handshake timed out")), timeoutMs);
    request.on("error", error => {
      clearTimeout(timeout);
      reject(error);
    });
    request.once("response", response => {
      clearTimeout(timeout);
      // Rejected requests have no body worth reading or logging.
      response.destroy();
      const error = new Error(`Relay rejected connection (${response.statusCode})`);
      if (role === "offer" && response.statusCode === 408) error.code = "OFFER_EXPIRED";
      reject(error);
    });
    request.once("upgrade", (response, socket, head) => {
      clearTimeout(timeout);
      socket.on("error", () => socket.destroy());
      if (response.statusCode !== 101 || response.headers.upgrade !== protocol) {
        socket.destroy();
        reject(new Error("Invalid relay upgrade"));
        return;
      }
      if (head.length) socket.unshift(head);
      resolve(socket);
    });
    request.end();
  });
}

// The destination is supplied by the desktop owner, never by the phone or relay.
function attachLocalService(tunnel, port) {
  if (!validPort(port) || tunnel.destroyed) throw new TypeError("Invalid companion listener");
  const local = net.createConnection({ host, port });
  bridge(tunnel, local);
  return local;
}

module.exports = { connectRelay, attachLocalService, validHost, validPort };
