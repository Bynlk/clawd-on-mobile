"use strict";

// Run only against a dedicated emulator. Both the model and the permission receiver are loopback fixtures.
const fs = require("node:fs");
const path = require("node:path");
const http = require("node:http");
const { fork, spawn, execFileSync } = require("node:child_process");
const { once } = require("node:events");
const { pathToFileURL } = require("node:url");
const { randomUUID } = require("node:crypto");
const { setTimeout: delay } = require("node:timers/promises");
const { interfaces } = require("../host/mobile");
const vm = require("node:vm");
const local = process.argv[2];
const executable = process.env.COMPANION_CLAUDE_BIN;
if (process.platform !== "win32" || !interfaces().includes(local) || !executable || !path.isAbsolute(executable)) {
  throw Error("Select a local private IPv4 address and set COMPANION_CLAUDE_BIN");
}
const stage = require("../build").build({ host: true }).root;
const { attach } = require(path.join(stage, "src/companion/main.js"));
const { createRuntime } = require(path.join(stage, "src/companion/host/runtime.js"));
const baseDir = path.resolve(__dirname, "../.work");
fs.mkdirSync(baseDir, { recursive: true });
const run = fs.mkdtempSync(path.join(baseDir, "avd-claude-"));
const file = name => path.join(run, name);
const root = file("isolated");
const dirs = Object.fromEntries(["home", "workspace", "plugin"].map(name => [name, path.join(root, name)]));
for (const dir of Object.values(dirs)) fs.mkdirSync(dir, { recursive: true });

const handlers = new Map();
const owner = { isDestroyed: () => false, mainFrame: { url: pathToFileURL(path.join(stage, "src/settings.html")).href }, send() {} };
const win = { isDestroyed: () => false, webContents: owner };
const invoke = (channel, ...args) => handlers.get(channel)({ sender: owner, senderFrame: owner.mainFrame }, ...args);
const action = (op, params) => invoke("companion-plugins:android", { op, ...params });
const read = () => invoke("companion-plugins:snapshot");
async function until(check) {
  for (let i = 0; i < 150; i++) {
    if (check()) return;
    await delay(100);
  }
  throw Error("Desktop state timeout");
}
const home = dirs.home;
const project = dirs.workspace;
const sample = path.join(project, "sample.txt");
const marker = "CLAWD_SYNTHETIC_READ_ONLY";
fs.writeFileSync(sample, marker, { flag: "wx" });
const session = randomUUID();
let permissionCalls = 0, apiCalls = 0, toolResult = false, matchesFile = false;
let api, childPid, profileKey, close, child, closing = false;
let submitted = 0, notices = 0, shared = false, result;
const SHA = "bb0f7767121baea962322d232a3181195fe49d43";
const modules = {
  "./shortcut-actions": { getDefaultShortcuts: () => ({}) },
  "./permission-reminder": { reminderHolds: () => false },
  "./permission-review": { isPermissionReviewEnabled: () => false },
  "./permission-review-command": { reviewStampAllows: () => false },
  "./i18n": { createTranslator: () => key => key },
  "../agents/opencode-family": { isOpencodeFamily: () => false, isOpencodeFamilyEntry: () => false },
  "../hooks/server-config": { CLAWD_SERVER_HEADER: "x-test", CLAWD_SERVER_ID: "isolated" },
  path,
};
function load(name) {
  const code = execFileSync("git", ["show", SHA + ":src/" + name + ".js"], {
    cwd: path.resolve(__dirname, "../.."), encoding: "utf8",
  });
  const module = { exports: {} };
  vm.runInNewContext(code, { module, exports: module.exports, require: id => modules[id] ?? {},
    process: { platform: "win32" }, AbortController, setTimeout, clearTimeout, Buffer, URL, setImmediate, clearImmediate });
  return modules["./" + name] = module.exports;
}
for (const name of ["passive-notify-entry", "secret-redact", "text-scale", "permission-overflow-model", "bubble-format"]) load(name);
const { classifyPermissionInteraction } = load("permission-automation-policy");
const permission = load("permission");
function reply(res, body, first) {
  const block = first ? { type: "tool_use", id: "toolu_isolated_read", name: "Read", input: { file_path: sample } }
    : { type: "text", text: "Isolated done" };
  const end = first ? "tool_use" : "end_turn";
  const base = { id: "msg_isolated_" + apiCalls, type: "message", model: "claude-opus-4-6", role: "assistant",
    content: [], usage: { input_tokens: 10, output_tokens: 10 }, stop_reason: null, stop_sequence: null };
  if (!body.stream) {
    res.writeHead(200, { "Content-Type": "application/json" });
    return res.end(JSON.stringify({ ...base, content: [block], stop_reason: end }));
  }
  const events = [
    { type: "message_start", message: base },
    { type: "content_block_start", index: 0, content_block: first ? { ...block, input: {} } : { ...block, text: "" } },
    { type: "content_block_delta", index: 0, delta: first ? { type: "input_json_delta", partial_json: JSON.stringify(block.input) }
      : { type: "text_delta", text: block.text } },
    { type: "content_block_stop", index: 0 },
    { type: "message_delta", delta: { stop_reason: end, stop_sequence: null }, usage: { output_tokens: 10 } },
    { type: "message_stop" },
  ];
  res.writeHead(200, { "Content-Type": "text/event-stream" });
  return res.end(events.map(e => "event: " + e.type + "\ndata: " + JSON.stringify(e) + "\n\n").join(""));
}
const server = http.createServer(async (req, res) => {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  const raw = Buffer.concat(chunks).toString("utf8");
  const body = raw ? JSON.parse(raw) : {};
  if (req.url === "/permission") {
    permissionCalls++;
    matchesFile = body.hook_event_name === "PermissionRequest" && body.session_id === session &&
      body.tool_name === "Read" && body.tool_input?.file_path === sample;
    if (!matchesFile) return res.writeHead(400).end();
    try {
      const entry = { res, sessionId: session, rawSessionId: session, profileId: "local", agentId: "claude-code",
        toolName: body.tool_name, toolInput: body.tool_input, suggestions: [], createdAt: Date.now(),
        interaction: classifyPermissionInteraction({ agentId: "claude-code", toolName: body.tool_name }) };
      api.addPendingPermission(entry);
      if (!api.maybeStartRemoteApproval(entry)) throw Error("Registration failed");
      await new Promise(resolve => setImmediate(resolve));
      const [card] = read().approvalRows;
      const [device] = read().lan.devices;
      if (!card || !device?.claudeAlerts || device.online) throw Error("Expected one background grant");
      await action("shareApproval", { id: device.id, requestId: card.id });
      if (read().approvalError) throw Error("Review rejected");
      shared = true;
      return;
    } catch (error) {
      console.error(error.message);
      if (!res.headersSent) res.writeHead(500).end();
    }
  }
  if (req.url.startsWith("/v1/messages")) {
    apiCalls++;
    toolResult ||= raw.includes(marker);
    return reply(res, body, apiCalls === 1);
  }
  res.writeHead(404).end();
});
async function main() {
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  const runtime = { id: session, rawSessionId: session, agentId: "claude-code", cwd: project, pidReachable: true,
    get agentPid() { return childPid; } };
  api = permission({ sessions: new Map([[session, runtime]]), lang: "en", win: { isDestroyed: () => false },
    getRemoteApprovalClients: () => close.approvalClients(), getBubblePolicy: () => ({ enabled: false, autoCloseMs: 0 }),
    getPetWindowBounds: () => ({ x: 0, y: 0, width: 100, height: 100 }),
    getNearestWorkArea: () => ({ x: 0, y: 0, width: 1200, height: 800 }),
    getHitRectScreen: () => null, getHudReservedOffset: () => 0,
    repositionUpdateBubble() {}, subscribeShortcuts: () => () => {} });
  close = attach({
    ipcMain: { handle: (name, fn) => handlers.set(name, fn), removeHandler: name => handlers.delete(name) },
    secureStorage: { isEncryptionAvailable: () => true, encryptString(value) { profileKey = value; return Buffer.from("fixture"); },
      decryptString() { return profileKey; } },
    getSettingsWindow: () => win, profile: dirs.plugin, readSessions: () => ({ sessions: childPid ? [runtime] : [] }),
    readRuntime: () => runtime, pending: () => api.pendingPermissions, isPermissionEntryLive: entry => api.isPermissionEntryLive(entry),
    reviewQuestion: async (_win, { device, request }) => device.background === true && request.detail === "sample.txt",
  }, supplied => createRuntime({ ...supplied, fork,
    async onRequest(input) {
      const response = await supplied.onRequest(input);
      if (input.op === "claudeNoticeState" && response.pending) notices++;
      if (input.op === "answerReadApproval" && response.ok) submitted++;
      return response;
    }
  }));
  invoke("companion-plugins:set-enabled", true);
  await until(() => read().status === "running");
  await action("start", { host: local });
  await until(() => read().lan?.running);
  await action("approvalsEnabled", { allowed: true });
  console.log(path.basename(run));
  const deadline = Date.now() + 1200000;
  let decision, previous;
  while (!closing && Date.now() < deadline) {
    const [device] = read().lan.devices;
    if (read().lan.devices.length > 1) throw Error("Unexpected pairing");
    if (fs.existsSync(file("action"))) {
      const command = fs.readFileSync(file("action"), "utf8").trim();
      fs.unlinkSync(file("action"));
      if (command === "stop") break;
      if (command === "renew") {
        await action("invite");
        await until(() => read().lan.invite?.qr);
        fs.writeFileSync(file("pair.gif"), Buffer.from(read().lan.invite.qr.split(",")[1], "base64"), { mode: 0o600 });
        fs.writeFileSync(file("pin"), read().lan.pin);
      }
      if (command === "grant" && device) {
        await action("grant", { id: device.id, allowed: true });
        await until(() => read().lan.devices[0].allowed);
        await action("activity", { id: device.id, allowed: true });
      }
      if (!child && ["allow", "deny"].includes(command)) decision = command;
    }
    if (decision && !child && device?.claudeAlerts && !device?.online && !device?.decisionAlerts) {
      child = startCli();
      child.once("close", code => {
        result = { code, toolResult, matchesFile, apiCalls, permissionCalls,
          success: code === 0 && matchesFile && permissionCalls === 1 && apiCalls >= 2 && notices > 0 &&
            toolResult === (decision === "allow") && submitted === 1 };
      });
    }
    const data = { paired: !!device, online: !!device?.online, enabled: !!device?.claudeAlerts,
      started: !!child, shared, notices, submitted, result };
    const json = JSON.stringify(data);
    if (json !== previous) {
      fs.writeFileSync(file("state.tmp"), json);
      // A PowerShell reader may hold the destination briefly on Windows.
      for (let i = 0; ; i++) {
        try { fs.renameSync(file("state.tmp"), file("status.json")); break; }
        catch (error) {
          if (i >= 20 || !["EPERM", "EACCES", "EBUSY"].includes(error.code)) throw error;
          await delay(25);
        }
      }
      previous = json;
    }
    await delay(180);
  }
  if (!result?.success) throw Error("No successful isolated decision");
}

function startCli() {
  const url = "http://127.0.0.1:" + server.address().port;
  fs.writeFileSync(path.join(home, "settings.json"), JSON.stringify({
    permissions: { ask: ["Read"] },
    hooks: { PermissionRequest: [{ matcher: "Read", hooks: [{ type: "http", url: url + "/permission", timeout: 65 }] }] },
  }));
  fs.writeFileSync(path.join(home, ".claude.json"), JSON.stringify({
    hasCompletedOnboarding: true, theme: "dark", customApiKeyResponses: { approved: ["fake-only"] },
    projects: { [project.replaceAll("\\", "/")]: { hasTrustDialogAccepted: true } },
  }));
  const child = spawn(executable, ["-p", "Read the synthetic file.", "--session-id", session, "--tools", "Read",
    "--setting-sources", "user", "--strict-mcp-config", "--permission-mode", "default", "--output-format", "json"],
  { cwd: project, windowsHide: true, env: {
    SystemRoot: process.env.SystemRoot, PATH: path.join(process.env.SystemRoot, "System32"),
    HOME: home, USERPROFILE: home, APPDATA: home, LOCALAPPDATA: home, CLAUDE_CONFIG_DIR: home, TEMP: home, TMP: home,
    HTTP_PROXY: "http://127.0.0.1:1", HTTPS_PROXY: "http://127.0.0.1:1", NO_PROXY: "127.0.0.1",
    ANTHROPIC_BASE_URL: url, ANTHROPIC_API_KEY: "fake-only",
    CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: "1", DISABLE_AUTOUPDATER: "1",
  } });
  childPid = child.pid;
  child.stdin.end();
  child.stdout.resume();
  child.stderr.resume();
  const timeout = setTimeout(() => child.kill(), 85000);
  child.once("close", () => clearTimeout(timeout));
  return child;
}

for (const event of ["SIGINT", "SIGTERM"]) process.once(event, () => { closing = true; });
main().catch(error => { console.error(error.message); process.exitCode = 1; }).finally(() => {
  if (child?.exitCode === null) child.kill();
  close?.();
  server.close();
  server.closeAllConnections();
  fs.rmSync(file("pair.gif"), { force: true });
});
