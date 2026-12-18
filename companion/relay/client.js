"use strict";

const https = require("node:https");
const net = require("node:net");
const { bridge, host, protocol } = require("./server");

const validPort = port => Number.isInteger(port) && port > 0 && port <= 65535;

function connectRelay({ port, ca, route, role, secret, signal, timeoutMs = 20_000 }) {
  if (!validPort(port) || !ca || typeof route !== "string" || !/^[0-9a-f]{32}$/.test(route)
    || !["offer", "dial"].includes(role) || typeof secret !== "string" || !/^[0-9a-f]{64}$/.test(secret)
    || !Number.isSafeInteger(timeoutMs) || timeoutMs < 1 || timeoutMs > 60_000) {
    return Promise.reject(new TypeError("Invalid relay endpoint"));
  }
  return new Promise((resolve, reject) => {
    const request = https.request({ hostname: host, port, ca, agent: false, signal, minVersion: "TLSv1.2",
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
      reject(new Error(`Relay rejected connection (${response.statusCode})`));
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

module.exports = { connectRelay, attachLocalService };
