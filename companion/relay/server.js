"use strict";

const { createHash, timingSafeEqual } = require("node:crypto");
const https = require("node:https");
const { isIP } = require("node:net");

const host = "127.0.0.1";
const protocol = "clawd-relay-v1";
const routePattern = /^[0-9a-f]{32}$/;
const secretPattern = /^[0-9a-f]{64}$/;
const endpoint = /^\/v1\/(offer|dial)\/([0-9a-f]{32})$/;
const upgraded = `HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: ${protocol}\r\n\r\n`;

function digest(secret) {
  return createHash("sha256").update(secret, "ascii").digest();
}

function reject(socket, status) {
  socket.setTimeout(1000, () => socket.destroy());
  socket.end(`HTTP/1.1 ${status}\r\nConnection: close\r\nContent-Length: 0\r\n\r\n`);
}

// Backpressure and buffering are kept in the socket streams. There is no offline queue.
function bridge(first, second) {
  for (const [socket, peer] of [[first, second], [second, first]]) {
    socket.once("error", () => peer.destroy());
    socket.once("close", () => peer.destroy());
    socket.pipe(peer);
  }
}

function createRelay({ key, cert, waitMs = 15_000, idleMs = 60_000, listenHost = host, listenPort = 0 }) {
  if (typeof listenHost !== "string" || !isIP(listenHost) || !Number.isInteger(listenPort)
    || listenPort < 0 || listenPort > 65535) throw new TypeError("Invalid relay listener");
  if (!Number.isSafeInteger(waitMs) || waitMs < 1 || waitMs > 60_000
    || !Number.isSafeInteger(idleMs) || idleMs < 1 || idleMs > 120_000) {
    throw new RangeError("Invalid relay timeout");
  }
  const routes = new Map();
  const credentials = new Set();
  const sockets = new Set();
  let stopped = false;
  const server = https.createServer({ key, cert, minVersion: "TLSv1.2", maxHeaderSize: 4096,
    handshakeTimeout: 5000, headersTimeout: 5000, requestTimeout: 5000, connectionsCheckingInterval: 1000 },
  (_req, res) => res.writeHead(404, { Connection: "close" }).end());
  server.maxConnections = 128;
  server.on("connection", socket => {
    sockets.add(socket);
    socket.once("close", () => sockets.delete(socket));
  });

  function revoke(id) {
    const route = routes.get(id);
    if (!route) return false;
    routes.delete(id);
    for (const socket of route.sockets) socket.destroy();
    return true;
  }

  function addRoute(id, { offerDigest, dialDigest }) {
    if (stopped || routes.has(id) || routes.size >= 32 || credentials.size >= 2048
      || typeof id !== "string" || !routePattern.test(id)
      || typeof offerDigest !== "string" || !secretPattern.test(offerDigest)
      || typeof dialDigest !== "string" || !secretPattern.test(dialDigest)
      || offerDigest === dialDigest || credentials.has(offerDigest) || credentials.has(dialDigest)) {
      throw new TypeError("Invalid relay route or credentials");
    }
    credentials.add(offerDigest);
    credentials.add(dialDigest);
    routes.set(id, { offer: Buffer.from(offerDigest, "hex"), dial: Buffer.from(dialDigest, "hex"),
      waiting: null, active: 0, sockets: new Set() });
  }

  server.on("upgrade", (request, socket, head) => {
    socket.on("error", () => socket.destroy());
    const match = endpoint.exec(request.url);
    const auth = /^Bearer ([0-9a-f]{64})$/.exec(request.headers.authorization || "");
    if (request.method !== "GET" || request.headers.upgrade !== protocol || !match || head.length
      || request.headers["transfer-encoding"] !== undefined || request.headers["content-length"] !== undefined) {
      return reject(socket, "400 Bad Request");
    }
    const [, role, id] = match;
    const route = routes.get(id);
    if (stopped || !auth || request.headersDistinct.authorization?.length !== 1 || !route
      || !timingSafeEqual(route[role], digest(auth[1]))) {
      return reject(socket, "403 Forbidden");
    }
    if (role === "offer") {
      if (route.waiting && !route.waiting.socket.destroyed) return reject(socket, "409 Conflict");
      const earlyData = () => socket.destroy();
      route.waiting = { socket, earlyData };
      route.sockets.add(socket);
      socket.setTimeout(waitMs, () => socket.destroy());
      socket.once("data", earlyData);
      socket.once("close", () => {
        if (route.waiting?.socket === socket) route.waiting = null;
        route.sockets.delete(socket);
      });
      return;
    }
    const waiting = route.waiting;
    if (!waiting || waiting.socket.destroyed || route.active >= 4) return reject(socket, "503 Unavailable");
    route.waiting = null;
    route.active++;
    route.sockets.add(socket);
    const desktop = waiting.socket;
    desktop.removeListener("data", waiting.earlyData);
    desktop.setTimeout(idleMs);
    socket.setTimeout(idleMs, () => socket.destroy());
    socket.once("close", () => {
      route.active--;
      route.sockets.delete(socket);
    });
    desktop.write(upgraded);
    socket.write(upgraded);
    bridge(desktop, socket);
  });

  function close() {
    stopped = true;
    for (const id of routes.keys()) revoke(id);
    for (const socket of sockets) socket.destroy();
    return new Promise(resolve => server.close(() => resolve()));
  }

  function listen() {
    if (stopped || server.listening) throw new Error("Relay unavailable");
    return new Promise((resolve, rejectListen) => {
      server.once("error", rejectListen);
      server.listen({ host: listenHost, port: listenPort, exclusive: true }, () => {
        server.removeListener("error", rejectListen);
        resolve(server.address().port);
      });
    });
  }

  return { addRoute, revoke, listen, close };
}

module.exports = { createRelay, protocol, host, digest, bridge };
