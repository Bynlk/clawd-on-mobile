"use strict";

// Manual emulator fixture. All credentials are temporary and scoped to this run.
const crypto = require("node:crypto");
const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const { execFile, spawn } = require("node:child_process");
const { createInterface } = require("node:readline");
const { once } = require("node:events");
const { setTimeout: delay } = require("node:timers/promises");
const { interfaces } = require("../host/mobile");
const { createHistory } = require("../host/history");
const { createDelivery } = require("../host/delivery");
const { createLan } = require("../plugins/android/lan");
const { createRelay, digest, host } = require("../relay/server");
const { offerSummaries } = require("../relay/desktop");
const { relayCertificate } = require("./relay-certificate");

const random = n => crypto.randomBytes(n).toString("hex");

async function startNative(dir) {
  const executable = process.env.COMPANION_CODEX_SMOKE;
  if (process.platform !== "win32" || !executable) throw Error("Set COMPANION_CODEX_SMOKE to enable native mode");
  const root = path.join(dir, "codex"), home = path.join(root, "home");
  const cwd = path.join(root, "workspace"), tmp = path.join(root, "tmp");
  for (const folder of [home, cwd, tmp]) fs.mkdirSync(folder, { recursive: true });
  fs.mkdirSync(path.join(cwd, ".git"));
  const answer = "mobile reply " + random(16);
  const api = http.createServer(async (req, res) => {
    if (req.url !== "/v1/responses") return res.writeHead(404).end();
    let body = "";
    for await (const chunk of req) body += chunk;
    const id = "resp_" + random(16);
    const item = { id: "msg_" + random(16), type: "message", role: "assistant", status: "completed",
      content: [{ type: "output_text", text: body.includes("TestMobile") ? answer : "native first reply", annotations: [] }] };
    const events = [
      { type: "response.created", response: { id, status: "in_progress" } },
      { type: "response.output_item.done", output_index: 0, item },
      { type: "response.completed", response: { id, status: "completed", output: [item],
        usage: { input_tokens: 4, output_tokens: 4, total_tokens: 8 } } },
    ];
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(events.map(event => "event: " + event.type + "\ndata: " + JSON.stringify(event) + "\n\n").join(""));
  });
  api.listen(0, "127.0.0.1");
  await once(api, "listening");
  const base = "http://127.0.0.1:" + api.address().port;
  fs.writeFileSync(path.join(home, "config.toml"), [
    "model_provider = \"fixture\"", "model = \"gpt-5.4\"", "check_for_update_on_startup = false",
    "web_search = \"disabled\"", "[analytics]", "enabled = false", "[feedback]", "enabled = false",
    "[model_providers.fixture]", "name = \"fixture\"", "base_url = \"" + base + "/v1\"",
    "wire_api = \"responses\"", "requires_openai_auth = false", "",
  ].join("\n"));
  const env = { ...process.env, CODEX_HOME: home, HOME: root, USERPROFILE: root, APPDATA: root,
    LOCALAPPDATA: root, TEMP: tmp, TMP: tmp, HTTP_PROXY: "http://127.0.0.1:1",
    HTTPS_PROXY: "http://127.0.0.1:1", ALL_PROXY: "http://127.0.0.1:1",
    NO_PROXY: "127.0.0.1", OPENAI_BASE_URL: base + "/v1" };
  const child = spawn(executable, ["app-server", "--stdio"], { cwd, env, windowsHide: true });
  child.stderr.resume();
  const inbox = [];
  createInterface({ input: child.stdout }).on("line", line => {
    try { inbox.push(JSON.parse(line)); } catch { /* Ignore diagnostics. */ }
  });
  async function waitFor(check, label) {
    for (let n = 0; n < 200; n++) {
      const item = inbox.find(check);
      if (item) return item;
      if (child.exitCode !== null) throw Error("Codex exited while waiting for " + label);
      await delay(100);
    }
    throw Error("Timed out waiting for " + label);
  }
  let sequence = 0;
  async function rpc(method, params) {
    const id = ++sequence;
    child.stdin.write(JSON.stringify({ id, method, params }) + "\n");
    const result = await waitFor(item => item.id === id, method);
    if (!result.result) throw Error("Codex rejected " + method);
    return result.result;
  }
  await rpc("initialize", { clientInfo: { name: "codex-tui", version: "0.0.1" } });
  child.stdin.write('{"method":"initialized"}\n');
  const { thread } = await rpc("thread/start", { cwd, modelProvider: "fixture", model: "gpt-5.4",
    approvalPolicy: "never", sandbox: "read-only", ephemeral: false });
  const threadId = thread.id;
  await rpc("turn/start", { threadId, input: [{ type: "text", text: "isolated first turn" }] });
  const completed = item => item.method === "turn/completed" && item.params?.threadId === threadId;
  const first = await waitFor(completed, "first turn");
  if (first.params.turn.status !== "completed") throw Error("Native first turn failed");
  const history = createHistory({ codexHome: home });
  const target = { id: "codex:" + threadId, rawSessionId: threadId, agentId: "codex", cwd, codexHome: home };
  target.transcriptPath = await history.resolve(target);
  const metadata = JSON.parse(fs.readFileSync(target.transcriptPath, "utf8").split("\n")[0]).payload;
  target.codexOriginator = metadata.originator;
  const delivery = createDelivery({
    upstream: path.join(__dirname, "../.work/base/src"),
    queueOptions: { executableCandidates: [executable], env, homeDir: root,
      execFile(command, args, options, callback) { return execFile(command, args, { ...options, cwd, env }, callback); } },
  });
  const proof = await delivery.bind(target, [target]);
  if (!proof) throw Error("Native thread could not be bound");
  return { target, history, delivery, proof, answer, child, api, waitFor, completed };
}

async function main(address) {
  if (!interfaces().includes(address)) throw Error("Specify an available private IPv4 address");
  const base = path.join(__dirname, "../.work");
  fs.mkdirSync(base, { recursive: true });
  const dir = fs.mkdtempSync(path.join(base, "avd-relay-"));
  const file = name => path.join(dir, name);
  const counts = { tunnels: 0, history: 0, sends: 0, checks: 0, unexpected: 0 };
  const native = process.argv.includes("--native");
  const nativeFixture = native ? await startNative(dir) : null;
  const sessionId = native ? nativeFixture.target.rawSessionId : "isolated-android";
  let sent;
  let sending;
  let nativeAnswerDigest;
  let phone;
  let lease;
  let epoch;
  const lan = createLan({ dir, async requestChat(input) {
    if (input.relay && input.deviceId === phone && input.sessionId === sessionId &&
        input.lease === lease && input.relayEpoch === epoch) {
      if (input.op === "history") {
        counts.history++;
        if (native) {
          const page = await nativeFixture.history.page(nativeFixture.target);
          return { ok: true, before: null, messages: page.messages.map(message => ({ ...message, truncated: false })) };
        }
        return { ok: true, before: null, messages: [
          { id: "a".repeat(32), role: "assistant", text: "Isolated history", at: 42, truncated: false },
        ] };
      }
      if (input.op === "send" && input.text === "TestMobile" && !sent) {
        sent = input.operationId;
        counts.sends++;
        if (native) {
          sending = nativeFixture.delivery.send(nativeFixture.target, [nativeFixture.target], nativeFixture.proof,
            input.text, async () => nativeFixture.child.exitCode === null);
        }
        return { ok: true, status: "unknown" };
      }
      if (input.op === "result" && sent && input.operationId === sent) {
        counts.checks++;
        const status = native ? await sending : "queued";
        if (native && status === "queued") {
          await nativeFixture.waitFor(nativeFixture.completed, "mobile turn");
          const page = await nativeFixture.history.page(nativeFixture.target);
          const reply = [...page.messages].reverse().find(message => message.role === "assistant" &&
            message.text.includes("mobile reply"));
          nativeAnswerDigest = reply && crypto.createHash("sha256").update(reply.text).digest("hex");
        }
        return { ok: true, status };
      }
    }
    counts.unexpected++;
    return { ok: false, error: "denied" };
  } });
  const tls = relayCertificate();
  const fingerprint = new crypto.X509Certificate(tls.cert).fingerprint256.replaceAll(":", "").toLowerCase();
  const relay = createRelay(tls);
  const route = random(16), offer = random(32), dial = random(32);
  let stop;
  let ending = false;
  process.once("SIGINT", () => { ending = true; });
  process.once("SIGTERM", () => { ending = true; });
  try {
    const desktop = await lan.start(address);
    const accept = lan.relayAcceptor(false, true, true);
    relay.addRoute(route, { offerDigest: digest(offer).toString("hex"), dialDigest: digest(dial).toString("hex") });
    const port = await relay.listen();
    const connect = () => offerSummaries({ hostname: host, port, ca: tls.cert, fingerprint, route, secret: offer },
      socket => { counts.tunnels++; return accept(socket); });
    stop = connect();
    fs.writeFileSync(file("route.json"), JSON.stringify({
      version: 1, host, port, fingerprint, route, dialSecret: dial, desktopPin: desktop.pin,
    }), { mode: 0o600 });
    lan.setSessions([{ id: sessionId, title: native ? "Codex · " + sessionId.slice(0, 8) : "Isolated target",
      project: native ? "workspace" : "Fixture", agent: "Codex",
      activity: "done", updatedAtMillis: Date.now() }]);
    const renew = async () => {
      const { invite } = await lan.invite();
      fs.writeFileSync(file("pair.gif"), Buffer.from(invite.qr.split(",")[1], "base64"), { mode: 0o600 });
    };
    await renew();
    console.log(JSON.stringify({ dir: path.basename(dir), port }));
    const end = Date.now() + 1800000;
    let previous;
    while (!ending && Date.now() < end) {
      const devices = lan.snapshot().devices;
      if (devices.length > 1) throw Error("Unexpected second device");
      const current = devices[0];
      if (fs.existsSync(file("action"))) {
        const action = fs.readFileSync(file("action"), "utf8").trim();
        fs.unlinkSync(file("action"));
        if (action === "stop") break;
        if (action === "renew") await renew();
        if (action === "down") { stop?.(); stop = null; }
        if (action === "up" && !stop) stop = connect();
        if (action === "grant" && current) {
          phone = current.id;
          lan.grant(phone, true);
          lan.activity(phone, true);
        }
        if (action === "write" && phone && current?.relayInteractive) {
          lease = current.relayLease;
          epoch = random(16);
          lan.shareRelayHistory(phone, sessionId, true, lease, "write", epoch);
        }
        if (action === "withdraw" && phone) lan.shareRelayHistory(phone, sessionId, false);
      }
      const status = JSON.stringify({ ...counts, ...(nativeAnswerDigest ? { answerDigest: nativeAnswerDigest } : {}),
        paired: !!current, granted: !!current?.allowed,
        lastDirect: current?.lastSeen || 0, interactive: !!current?.relayInteractive, writing: !!current?.relayWrites?.length });
      if (previous !== status) {
        fs.writeFileSync(file("status.part"), status);
        fs.renameSync(file("status.part"), file("status.json"));
        previous = status;
      }
      await delay(150);
    }
  } finally {
    stop?.();
    await Promise.allSettled([relay.close(), lan.stop()]);
    nativeFixture?.child.kill();
    nativeFixture?.api.close();
    for (const name of ["pair.gif", "route.json", "lan.json"]) fs.rmSync(file(name), { force: true });
  }
}

main(process.argv[2]).catch(error => { console.error(error.message); process.exitCode = 1; });
