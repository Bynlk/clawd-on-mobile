"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { createHash } = require("node:crypto");
const { READY, PING, PONG } = require("../sdk/lifecycle");

const directory = path.join(__dirname, "../plugins/android");
const entry = path.join(directory, "index.js");
const version = "0.1.0";

// This is a fixed, bundled plugin. The manifest cannot select a file to run.
// Its checksum detects packaging errors, not untrusted plugin publishers.
function validPlugin() {
  const manifest = JSON.parse(fs.readFileSync(path.join(directory, "manifest.json"), "utf8"));
  const code = fs.readFileSync(entry, "utf8").replace(/\r\n/g, "\n");
  const digest = createHash("sha256").update(code).digest("hex");
  return manifest.id === "android" && manifest.version === version && manifest.api === 1
    && manifest.source === "builtin" && manifest.entry === "index.js"
    && Array.isArray(manifest.platforms) && manifest.platforms.includes(process.platform)
    && Array.isArray(manifest.permissions) && manifest.permissions.length === 7
    && manifest.permissions.join(",") === "network.lan,network.relay,storage.devices,sessions.summary,sessions.reply.once,sessions.history,sessions.send"
    && manifest.integrity === "sha256-lf:" + digest;
}

function launch(file, args, options) {
  return require("electron").utilityProcess.fork(file, args, options);
}

function createRuntime({ onChange = () => {}, profile, onRequest, fork = launch, startMs = 8_000, heartbeatMs = 10_000 } = {}) {
  let stopped = false;
  let current = null;
  let state = Object.freeze({ enabled: false, status: "disabled", error: null, version });

  function publish(status, error = null) {
    if (state.status === status && state.error === error) return state;
    const enabled = status === "starting" || status === "running";
    state = Object.freeze({ enabled, status, error, version });
    try { onChange(state); } catch { /* A closed settings window cannot own process lifetime. */ }
    return state;
  }

  function retire(run, error, exited = false) {
    if (run !== current) return state;
    current = null;
    clearTimeout(run.timer);
    if (!exited && run.child) {
      // An immediate toggle can arrive before Electron reports a PID.
      const child = run.child;
      const kill = () => {
        try { return child.kill(); } catch { return false; }
      };
      if (!child.pid) child.once("spawn", kill);
      if (!kill() && child.pid) {
        // Retry the same handle, never a potentially recycled OS process ID.
        const retry = setTimeout(kill, 500);
        retry.unref();
        child.once("exit", () => clearTimeout(retry));
      }
    }
    return error ? publish("error", error) : publish("disabled");
  }

  function schedulePing(run) {
    run.timer = setTimeout(() => {
      if (run !== current) return;
      run.expect = PONG;
      run.timer = setTimeout(() => retire(run, "HEARTBEAT_TIMEOUT"), heartbeatMs);
      try {
        if (run.child.postMessage) run.child.postMessage(PING);
        else run.child.send(PING);
      } catch {
        retire(run, "PROCESS_EXIT");
      }
    }, heartbeatMs);
  }

  function setEnabled(enabled) {
    if (typeof enabled !== "boolean") throw new TypeError("Expected a boolean");
    if (stopped) return state;
    if (!enabled) return current ? retire(current) : publish("disabled");
    if (current) return state;

    try {
      if (!validPlugin()) return publish("error", "INVALID_PLUGIN");
    } catch {
      return publish("error", "INVALID_PLUGIN");
    }

    const run = { child: null, expect: READY, timer: null };
    current = run;
    publish("starting");
    if (run !== current) return state;
    try {
      // Avoid forwarding parent API keys, proxy settings or Node launch flags.
      const env = process.env.SystemRoot ? { SystemRoot: process.env.SystemRoot } : {};
      const child = fork(entry, profile ? [profile] : [], { env, stdio: "ignore", execArgv: [], serviceName: "Android Companion" });
      run.child = child;
      run.timer = setTimeout(() => retire(run, "START_TIMEOUT"), startMs);
      child.on("error", () => retire(run, "PROCESS_EXIT"));
      child.once("exit", () => retire(run, "PROCESS_EXIT", true));
      child.on("message", value => {
        if (run !== current) return;
        if (value?.type === "android:request" && state.status === "running" && run.authorized &&
            typeof value.requestId === "string" && /^[a-f0-9]{32}$/.test(value.requestId) && onRequest) {
          // The utility process can serve several LAN lifetimes. Check ownership
          // both before entering the host and after an asynchronous operation.
          const session = run.session;
          const live = () => current === run && session && run.session === session;
          Promise.resolve().then(() => live() ? onRequest(value.request) : undefined)
            .catch(() => ({ ok: false, error: "unavailable" }))
            .then(response => {
              if (live()) android({ op: "response", requestId: value.requestId, response });
            }).catch(() => retire(run, "PROCESS_EXIT"));
          return;
        }
        if (value?.type === "android:state" && state.status === "running" && run.authorized) {
          state = Object.freeze({ ...state, lan: value.value, failed: value.failed === true });
          try { onChange(state); } catch { /* A closed panel cannot own the plugin. */ }
          return;
        }
        if (!run.expect || value !== run.expect) return retire(run, "PROTOCOL_ERROR");
        clearTimeout(run.timer);
        run.expect = null;
        schedulePing(run);
        publish("running");
      });
    } catch {
      return retire(run, "START_FAILED");
    }
    return state;
  }

  function android(command) {
    if (!current || state.status !== "running") throw Error("Plugin not running");
    if (command.op === "start") current.authorized = true;
    if (!current.authorized) throw Error("LAN not enabled");
    const run = current;
    const child = run.child;
    const value = { ...command, type: "android:control" };
    const { op, allowed, mode } = command;
    if (op === "stop" || op === "start") run.session = null;
    const withdrawal = op === "stop" || op === "relayStop" || op === "cancelRelayProfile" || op === "revoke" || op === "clearReply" ||
      ((op === "grant" || op === "activity" || op === "relayHistory") && allowed === false) ||
      (op === "chat" && (mode === null || mode === "read")) ||
      (op === "relayHistory" && allowed === true && mode !== "write");
    // The plugin serves cached data independently. Losing a withdrawal must
    // retire that process, even if the host already invalidated chat access.
    try {
      if (child.postMessage) child.postMessage(value);
      else if (withdrawal) {
        if (child.connected === false) return retire(run, "REVOCATION_IPC_FAILED");
        // A false return can be backpressure. The callback reports delivery failure.
        child.send(value, error => {
          if (error) retire(run, "REVOCATION_IPC_FAILED");
        });
      } else child.send(value);
      if (op === "start" && current === run) run.session = Symbol();
    } catch (error) {
      if (!withdrawal) throw error;
      return retire(run, "REVOCATION_IPC_FAILED");
    }
    return state;
  }

  function stop() {
    stopped = true;
    return current ? retire(current) : publish("disabled");
  }

  return Object.freeze({ snapshot: () => state, setEnabled, android, stop });
}

module.exports = { createRuntime };
