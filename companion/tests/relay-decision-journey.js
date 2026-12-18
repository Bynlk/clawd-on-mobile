"use strict";

// Opt-in native journey. Uses a dedicated emulator and a loopback Responses fixture.
const fs = require("node:fs");
const path = require("node:path");
const http = require("node:http");
const { fork } = require("node:child_process");
const { once } = require("node:events");
const { pathToFileURL } = require("node:url");
const { randomUUID } = require("node:crypto");
const { setTimeout: delay } = require("node:timers/promises");
const { interfaces } = require("../host/mobile");
const { startPrivate } = require("../relay/private-start");
const { readDesktopRelay } = require("../relay/desktop-config");

const [local, port] = process.argv.slice(2);
const executable = process.env.COMPANION_CODEX_SMOKE;
if (!interfaces().includes(local) || !/^\d{4,5}$/.test(port) || !executable || !path.isAbsolute(executable)) {
  throw Error("Set COMPANION_CODEX_SMOKE and pass a local private IPv4 and unused port");
}
const stage = require("../build").build({ host: true }).root;
const { attach } = require(path.join(stage, "src/companion/main.js"));
const { createRuntime } = require(path.join(stage, "src/companion/host/runtime.js"));
const baseDir = path.resolve(__dirname, "../.work");
fs.mkdirSync(baseDir, { recursive: true });
const run = fs.mkdtempSync(path.join(baseDir, "avd-relay-"));
const file = name => path.join(run, name);
const root = file("isolated");
const dirs = Object.fromEntries(["home", "workspace", "tmp", "plugin"].map(name => [name, path.join(root, name)]));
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

let close, relay, endpoint, turn, call, profileKey;
let stopping = false;
const counts = { notices: 0, answers: 0, unexpected: 0, model: [] };
const api = http.createServer(async (req, res) => {
  if (req.url !== "/v1/responses") return res.writeHead(404).end();
  let body = "";
  for await (const chunk of req) body += chunk;
  const request = JSON.parse(body);
  let item;
  if (!call) {
    call = "call_" + randomUUID();
    const question = turn === "question";
    const args = question ? { questions: [{ id: "isolated_choice", header: "Fixture",
      question: "Synthetic decision reminder question", options: [{ label: "Fixture first", description: "A fixed choice" },
        { label: "Fixture second", description: "Another fixed choice" }] }] }
      : { cmd: "Write-Output 'isolated approval marker'", sandbox_permissions: "require_escalated",
        justification: "Harmless isolated validation" };
    item = { id: "fc_" + randomUUID(), call_id: call, type: "function_call", name: question ? "request_user_input" : "exec_command",
      status: "completed", arguments: JSON.stringify(args) };
  } else {
    const answer = request.input.find(part => part.type === "function_call_output" && part.call_id === call);
    const output = String(answer?.output);
    const status = output.includes("Fixture first") ? "first" : output.includes("isolated approval marker") ? "executed"
      : /rejected|declined|denied|cancelled/i.test(output) ? "declined" : "unexpected";
    counts.model.push({ turn, status });
    item = { id: "msg_" + randomUUID(), type: "message", role: "assistant", status: "completed",
      content: [{ type: "output_text", text: "Fixture complete.", annotations: [] }] };
  }
  const id = "resp_" + randomUUID();
  const events = [
    { type: "response.created", response: { id, status: "in_progress" } },
    { type: "response.output_item.added", output_index: 0, item },
    { type: "response.output_item.done", output_index: 0, item },
    { type: "response.completed", response: { id, status: "completed", output: [item],
      usage: { input_tokens: 4, output_tokens: 4, total_tokens: 8 } } }
  ];
  res.writeHead(200, { "Content-Type": "text/event-stream" });
  res.end(events.map(e => "event: " + e.type + "\ndata: " + JSON.stringify(e) + "\n\n").join(""));
});

(async () => {
  try {
    api.listen(0, "127.0.0.1");
    await once(api, "listening");
    const base = "http://127.0.0.1:" + api.address().port;
    const env = { SystemRoot: process.env.SystemRoot, PATH: path.join(process.env.SystemRoot, "System32"), CODEX_HOME: dirs.home,
      HOME: root, USERPROFILE: root, APPDATA: root, LOCALAPPDATA: root, TEMP: dirs.tmp, TMP: dirs.tmp,
      HTTP_PROXY: "http://127.0.0.1:1", HTTPS_PROXY: "http://127.0.0.1:1", ALL_PROXY: "http://127.0.0.1:1", NO_PROXY: "127.0.0.1" };
    fs.writeFileSync(path.join(dirs.home, "config.toml"), [
      'model_provider = "fixture"', 'model = "gpt-5.4"', 'check_for_update_on_startup = false',
      'chatgpt_base_url = "' + base + '"', 'web_search = "disabled"', '[analytics]', 'enabled = false',
      '[feedback]', 'enabled = false', '[model_providers.fixture]', 'name = "fixture"',
      'base_url = "' + base + '/v1"', 'wire_api = "responses"', 'requires_openai_auth = false',
    ].join("\n"));
    close = attach({
      ipcMain: { handle: (name, fn) => handlers.set(name, fn), removeHandler: name => handlers.delete(name) },
      secureStorage: { isEncryptionAvailable: () => true, encryptString(value) { profileKey = value; return Buffer.from("fixture"); },
        decryptString() { return profileKey; } },
      getSettingsWindow: () => win, profile: dirs.plugin, readSessions: () => ({ sessions: [] }), readRuntime: () => null,
      pending: () => [], isPermissionEntryLive: () => false,
      chooseCodex: async () => ({ executable, cwd: dirs.workspace, home: dirs.home, env, allowCommands: true }),
      chooseRelay: async () => ({ ...endpoint, backgroundNotices: true, managedDecisions: true }),
      reviewQuestion: async (_window, { device, request }) => device.relay === true &&
        (turn !== "question" || device.background === true) && request.agent === "Codex",
    }, supplied => createRuntime({ ...supplied, fork,
      async onRequest(input) {
        const response = await supplied.onRequest(input);
        if (input.op === "decisionNoticeState" && response.pending) counts.notices++;
        if (input.op.startsWith("answer") && response.ok) counts.answers++;
        if (input.op !== "noticeState" && !input.decisionRoute) counts.unexpected++;
        return response;
      },
    }));
    invoke("companion-plugins:set-enabled", true);
    await until(() => read().status === "running");
    await action("start", { host: local });
    await until(() => read().lan?.running);
    const profiles = path.join(root, "profiles");
    ({ relay } = await startPrivate(local, Number(port), read().lan.pin, profiles));
    endpoint = readDesktopRelay(path.join(profiles, "desktop.json"));
    fs.copyFileSync(path.join(profiles, "android.json"), file("route.json"), fs.constants.COPYFILE_EXCL);
    await action("relayStart");
    await until(() => read().lan.relayDecisions);
    await action("questionsEnabled", { allowed: true });
    await action("managedCodexStart");
    if (read().managedCodex.state !== "ready") throw Error("Isolated Codex did not start");
    const began = Date.now();
    let previous, requested = false, shared = false;
    for (const signal of ["SIGINT", "SIGTERM"]) process.once(signal, () => { stopping = true; });
    console.log(path.basename(run));
    while (!stopping && Date.now() - began < 1200000) {
      const view = read();
      const [device] = view.lan.devices;
      if (view.lan.decisionRoute || device?.relayLease) throw Error("Private relay identity in settings");
      const page = view.managedCodex;
      if (fs.existsSync(file("action"))) {
        const command = fs.readFileSync(file("action"), "utf8").trim();
        fs.unlinkSync(file("action"));
        if (command === "stop") break;
        if (command === "renew") {
          const last = view.lan.invite?.qr;
          await action("invite");
          await until(() => read().lan.invite?.qr && read().lan.invite.qr !== last);
          fs.writeFileSync(file("pair.gif"), Buffer.from(read().lan.invite.qr.split(",")[1], "base64"), { mode: 0o600 });
        }
        if (command === "grant" && device) {
          await action("grant", { id: device.id, allowed: true });
          await action("activity", { id: device.id, allowed: true });
        }
        if (command === "withdraw" && device) await action("grant", { id: device.id, allowed: false });
        if (command === "restart") {
          await action("relayStop");
          await until(() => !read().lan.relayActive);
          await action("relayStart");
          await until(() => read().lan.relayDecisions);
        }
        if (["question", "allow", "deny"].includes(command) && page.state === "ready") {
          turn = command;
          requested = true;
          shared = false;
          call = null;
        }
      }
      const eligible = turn === "question" ? device?.relayDecisionAlerts && !device.relayOnline && !device.online
        : device?.relayDecision && device.relayOnline;
      if (requested && eligible) {
        requested = false;
        await action("managedCodexPrompt", { prompt: "Validate isolated mobile decision " + turn });
      }
      if (page.question && !shared && eligible) {
        await action(turn === "question" ? "shareRelayQuestion" : "shareRelayCommand",
          { id: device.id, requestId: page.question.id });
        shared = read().managedCodex.question?.shared === true;
      }
      const status = { paired: Boolean(device), direct: Boolean(device?.online), foreground: Boolean(device?.relayOnline),
        background: Boolean(device?.relayDecisionAlerts), state: page.state, shared: Boolean(page.question?.shared), turn, ...counts };
      const encoded = JSON.stringify(status);
      if (encoded !== previous) {
        fs.writeFileSync(file("status.json"), encoded);
        fs.appendFileSync(file("timeline.jsonl"), JSON.stringify({ at: Date.now(), ...status }) + "\n");
        previous = encoded;
      }
      await delay(120);
    }
  } finally {
    close?.();
    if (relay) await relay.close();
    api.close();
    api.closeAllConnections();
    for (const name of ["pair.gif", "route.json"]) fs.rmSync(file(name), { force: true });
    if (path.dirname(root) === run && path.dirname(run) === baseDir && path.basename(root) === "isolated") {
      // Let native shutdown and its fallback timer finish before removing SQLite files.
      await delay(1600);
      await fs.promises.rm(root, { recursive: true, force: true, maxRetries: 8, retryDelay: 300 });
    }
  }
})().catch(error => { console.error(error.message); process.exitCode = 1; });
