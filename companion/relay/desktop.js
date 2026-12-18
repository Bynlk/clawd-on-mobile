"use strict";

const { setTimeout: delay } = require("node:timers/promises");
const { connectRelay } = require("./client");
const { validDesktopRelay } = require("./desktop-config");

function offerSummaries(endpoint, accept) {
  if (!validDesktopRelay(endpoint) || typeof accept !== "function") throw new Error("Invalid desktop relay");
  const abort = new AbortController();
  const { signal } = abort;
  const active = new Set();

  async function cycle() {
    let backoff = 1000;
    while (!signal.aborted) {
      try {
        const socket = await connectRelay({ ...endpoint, role: "offer", signal });
        if (signal.aborted || active.size >= 4) {
          socket.destroy();
        } else {
          active.add(socket);
          socket.once("close", () => active.delete(socket));
          let attached = false;
          try { attached = accept(socket); } finally { if (!attached) socket.destroy(); }
          if (!attached) throw new Error("LAN listener changed");
          backoff = 1000;
        }
      } catch (error) {
        if (signal.aborted) break;
        if (error.code === "OFFER_EXPIRED") {
          backoff = 1000;
          await delay(100, undefined, { signal, ref: false }).catch(() => {});
          continue;
        }
        await delay(backoff, undefined, { signal, ref: false }).catch(() => {});
        backoff = Math.min(backoff * 2, 15_000);
      }
    }
  }

  void cycle();
  return () => {
    abort.abort();
    for (const socket of active) socket.destroy();
  };
}

module.exports = { offerSummaries };
