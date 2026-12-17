"use strict";

// Opt-in test only. The real pinned state machine receives synthetic Agent events.
// No Agent process, user profile, real hook, external model or input automation.
const path = require("node:path");
const fs = require("node:fs");
const { setTimeout: wait } = require("node:timers/promises");

module.exports = function fixture(profile, src) {
  const loader = require(path.join(src, "theme-loader"));
  loader.init(src, profile);
  const pendingPermissions = [];
  const state = require(path.join(src, "state"))({
    theme: loader.loadTheme("clawd"), lang: "en", miniMode: false, doNotDisturb: false,
    pendingPermissions, t: key => key, processKill: () => true,
    playSound() {}, sendToRenderer() {}, syncHitWin() {}, sendToHitWin() {},
    buildContextMenu() {}, buildTrayMenu() {},
  });
  const { resolveSessionIdentity } = require(path.join(src, "session-key"));
  const { petState } = require(path.join(src, "companion/host/mobile"));
  const raw = "codex:00000000-0000-4000-8000-000000000023";
  const key = resolveSessionIdentity(raw, "local").sessionId;
  const options = { pending: () => pendingPermissions, readSessions: () => state.buildSessionSnapshot(),
    readRuntime: id => state.sessions.get(id) };
  const events = new Map([
    ["thinking", "UserPromptSubmit"], ["working", "PreToolUse"], ["juggling", "SubagentStart"],
    ["sweeping", "PreCompact"], ["notification", "Notification"], ["error", "PostToolUseFailure"],
    ["attention", "Stop"], ["idle", "SessionStart"],
  ]);
  function emit(name) {
    if (!events.has(name)) throw Error("Invalid fixture state");
    state.updateSession(key, name, events.get(name), {
      agentId: "codex", profileId: "local", rawSessionId: raw,
      agentPid: process.pid, cwd: path.join(profile, "Motion"),
    });
    const snapshot = options.readSessions();
    return { input: name, event: events.get(name), actual: state.sessions.get(key)?.state,
      projected: petState(snapshot, pendingPermissions, options.readRuntime) };
  }

  const dir = process.env.CLAWD_PET_RUN;
  const file = name => path.join(dir, name);
  const record = event => fs.appendFileSync(file("events.jsonl"),
    JSON.stringify({ at: Date.now(), ...event }) + "\n");
  async function run(evaluate, read) {
    const host = process.env.CLAWD_PET_ADDRESS;
    if (!(await read()).hosts.includes(host)) throw Error("Select a private interface");
    const action = command => evaluate("window.companionPlugins.android(" + JSON.stringify(command) + ")");
    await action({ op: "start", host });
    let previous = "";
    const until = Date.now() + 30 * 60 * 1000;
    while (Date.now() < until) {
      await wait(150);
      const lan = (await read()).lan;
      if (!lan?.running) continue;
      if (lan.devices.length > 1) throw Error("Unexpected additional pairing");
      const device = lan.devices[0];
      if (device) fs.writeFileSync(file("phone"), device.code);
      const command = fs.existsSync(file("command")) ? fs.readFileSync(file("command"), "utf8").trim() : "";
      if (!command || command === previous) continue;
      previous = command;
      const [, op, code] = command.split(" ");
      if (op === "stop") break;
      if (op === "invite" && !device) {
        await action({ op: "invite" });
        for (let n = 0; n < 50; n++) {
          await wait(100);
          const qr = (await read()).lan.invite?.qr;
          if (!qr) continue;
          fs.writeFileSync(file("pair.gif"), Buffer.from(qr.split(",")[1], "base64"));
          break;
        }
      } else if (["grant", "withdraw", "resume"].includes(op) && device && code === device.code) {
        if (op === "grant") {
          await action({ op: "grant", id: device.id, allowed: true });
          await wait(400);
        }
        await action({ op: "activity", id: device.id, allowed: op !== "withdraw" });
        fs.rmSync(file("pair.gif"), { force: true });
      } else if (events.has(op)) {
        record(emit(op));
        continue;
      } else {
        record({ rejected: true });
        continue;
      }
      record({ op });
    }
    await action({ op: "stop" });
  }
  return { options, emit, run, close() {
    state.cleanup();
    if (dir) fs.rmSync(file("pair.gif"), { force: true });
  } };
};
