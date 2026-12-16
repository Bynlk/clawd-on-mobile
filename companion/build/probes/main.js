"use strict";

// Technical probe only. Do not retain any upstream objects or session data.
const events = [];
let active = false;
module.exports = {
  events,
  start(readSnapshot) {
    if (active) return;
    readSnapshot();
    active = true;
    events.push("start");
  },
  stop() {
    if (!active) return;
    active = false;
    events.push("stop");
  },
  snapshot() { events.push("snapshot"); },
  visual() { events.push("visual"); },
  clients() { events.push("clients"); return []; },
};
