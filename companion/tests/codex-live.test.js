"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { spawn, execFile } = require("node:child_process");
const { randomUUID } = require("node:crypto");
const { once } = require("node:events");
const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const { createInterface } = require("node:readline");
const { setTimeout: sleep } = require("node:timers/promises");
const { createDelivery } = require("../host/delivery");
const { createHistory } = require("../host/history");

// Explicit opt-in. The executable is the only path inherited from the caller.
// Both the server and queue CLI run with a fresh profile and allowlisted env.
const executable = process.env.COMPANION_CODEX_SMOKE;
const testTui = process.env.COMPANION_CODEX_TUI === "1";
const testJourney = process.env.COMPANION_CHAT_JOURNEY === "1";

async function runJourney(target) {
  const run = spawn("pwsh.exe", ["-NoProfile", "-File", path.join(__dirname, "lan-journey.ps1")], {
    env: { ...process.env, CLAWD_TEST_CODEX: executable, CLAWD_TEST_THREAD: JSON.stringify(target) },
    windowsHide: true, stdio: "inherit",
  });
  assert.equal((await once(run, "close"))[0], 0);
}

test(testTui ? "live Codex terminal consumes an upstream queue entry in the original thread"
  : "live Codex app-server consumes an upstream queue entry and persists the second turn", {
  skip: process.platform !== "win32" || !executable, timeout: process.env.COMPANION_CHAT_JOURNEY ? 200000 : 60000
}, async t => {
  assert.ok(path.isAbsolute(executable));
  const root = fs.mkdtempSync(path.join(__dirname, "../.work/codex-live-"));
  const home = path.join(root, "home");
  const cwd = path.join(root, "workspace");
  const tmp = path.join(root, "tmp");
  for (const dir of [home, cwd, tmp]) fs.mkdirSync(dir);
  fs.mkdirSync(path.join(cwd, ".git"));
  let stop;
  t.after(async () => {
    await stop?.();
    fs.rmSync(root, { recursive: true, force: true, maxRetries: 5 });
  });

  const prompt = process.env.COMPANION_CHAT_JOURNEY ? "isolated mobile followup" : "local queue " + randomUUID();
  const answer = "local reply " + randomUUID();
  let received = 0;
  const api = http.createServer(async (req, res) => {
    if (req.url !== "/v1/responses") return res.writeHead(404).end();
    let body = "";
    for await (const chunk of req) body += chunk;
    const queued = body.includes(prompt);
    if (queued) received++;
    const id = "resp_" + randomUUID();
    const item = { id: "msg_" + randomUUID(), type: "message", role: "assistant", status: "completed",
      content: [{ type: "output_text", text: queued ? answer : "first reply", annotations: [] }] };
    const events = [
      { type: "response.created", response: { id, status: "in_progress" } },
      { type: "response.output_item.done", output_index: 0, item },
      { type: "response.completed", response: { id, status: "completed", output: [item],
        usage: { input_tokens: 4, output_tokens: 4, total_tokens: 8 } } }
    ];
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(events.map(e => "event: " + e.type + "\ndata: " + JSON.stringify(e) + "\n\n").join(""));
  });
  api.listen(0, "127.0.0.1");
  await once(api, "listening");
  t.after(() => { api.close(); api.closeAllConnections(); });
  const base = "http://127.0.0.1:" + api.address().port;
  const env = {
    SystemRoot: process.env.SystemRoot, PATH: path.join(process.env.SystemRoot, "System32"),
    CODEX_HOME: home, HOME: root, USERPROFILE: root, APPDATA: root, LOCALAPPDATA: root, TEMP: tmp, TMP: tmp,
    HTTP_PROXY: "http://127.0.0.1:1", HTTPS_PROXY: "http://127.0.0.1:1", ALL_PROXY: "http://127.0.0.1:1",
    NO_PROXY: "127.0.0.1", OPENAI_BASE_URL: base + "/v1"
  };
  fs.writeFileSync(path.join(home, "config.toml"), `
model_provider = "fixture"
model = "gpt-5.4"
check_for_update_on_startup = false
chatgpt_base_url = "${base}"
web_search = "disabled"
[analytics]
enabled = false
[feedback]
enabled = false
[model_providers.fixture]
name = "fixture"
base_url = "${base}/v1"
wire_api = "responses"
requires_openai_auth = false
`);
  if (testTui) {
    const python = process.env.COMPANION_TEST_PYTHON;
    const winpty = process.env.COMPANION_TEST_WINPTY;
    assert.ok(python && path.isAbsolute(python));
    assert.ok(winpty && path.isAbsolute(winpty));
    fs.appendFileSync(path.join(home, "config.toml"), `
[projects.${JSON.stringify(cwd)}]
trust_level = "trusted"
[windows]
sandbox = "unelevated"
`);
    const script = [
      "import sys,threading",
      "sys.path.insert(0,sys.argv[1])",
      "from winpty import PtyProcess",
      "p=PtyProcess.spawn(sys.argv[2:])",
      "def drain():",
      " try:",
      "  while p.isalive(): sys.stderr.write(p.read()); sys.stderr.flush()",
      " except (EOFError,OSError): pass",
      "threading.Thread(target=drain,daemon=True).start()",
      "try:",
      " print(p.pid,flush=True)",
      " sys.stdin.readline()",
      "finally:",
      " p.close(force=True)",
    ].join("\n");
    const cli = spawn(python, ["-X", "utf8", "-I", "-c", script, winpty, executable, "--no-daemon", "--sandbox", "read-only",
      "--ask-for-approval", "never", "--no-alt-screen", "isolated first turn"], {
      cwd, env, windowsHide: true,
    });
    const stopped = once(cli, "close");
    let terminalOutput = "";
    cli.stderr.setEncoding("utf8").on("data", value => { terminalOutput = (terminalOutput + value).slice(-4096); });
    stop = async () => { cli.stdin.end(); await stopped; };
    const [rawPid] = await Promise.race([once(cli.stdout, "data"), stopped]);
    const pid = Number(String(rawPid).trim());
    assert.ok(Number.isSafeInteger(pid) && pid > 0 && cli.exitCode === null);
    const history = createHistory({ codexHome: home });
    let target;
    async function until(check, label) {
      for (let i = 0; i < 150; i++) {
        assert.equal(cli.exitCode, null);
        try { process.kill(pid, 0); }
        catch {
          const diagnostic = terminalOutput.replace(/\x1b\[[0-?]*[ -/]*[@-~]/g, "").replace(/[\p{Cc}\p{Cf}]+/gu, " ").trim();
          assert.fail("Isolated terminal stopped: " + diagnostic);
        }
        const result = await check();
        if (result) return result;
        await sleep(200);
      }
      assert.fail(label);
    }
    await until(async () => {
      const root = path.join(home, "sessions");
      if (!fs.existsSync(root)) return false;
      const transcripts = fs.readdirSync(root, { recursive: true }).filter(name => /rollout-.*\.jsonl$/.test(name));
      if (transcripts.length !== 1) return false;
      const file = path.join(root, transcripts[0]);
      let header;
      try { header = JSON.parse(fs.readFileSync(file, "utf8").split("\n", 1)[0]); }
      catch { return false; }
      assert.equal(header.type, "session_meta");
      const { id, originator } = header.payload;
      target = { id: "codex:" + id, rawSessionId: id, agentId: "codex", cwd, codexHome: home, transcriptPath: file,
        codexOriginator: originator, agentPid: pid };
      return (await history.page(target)).messages.some(m => m.text === "first reply");
    }, "initial interactive turn was not logged");
    if (testJourney) {
      await runJourney(target);
    } else {
      const delivery = createDelivery({ upstream: path.join(__dirname, "../.work/base/src"),
        queueOptions: { executableCandidates: [executable], env, homeDir: root,
          execFile(command, args, options, callback) {
            assert.equal(command, executable);
            assert.deepEqual(args, ["queue", "--thread=" + target.rawSessionId, "--message=" + prompt]);
            return execFile(command, args, { ...options, cwd, env }, callback);
          } } });
      const proof = await delivery.bind(target, [target]);
      assert.ok(proof);
      assert.equal(await delivery.send(target, [target], proof, prompt, async () => {
        process.kill(pid, 0);
        return true;
      }), "queued");
    }
    const messages = await until(async () => {
      const page = await history.page(target);
      return page.messages.some(m => m.text === answer) && page.messages;
    }, "original interactive thread did not consume the queued entry");
    assert.equal(received, 1);
    assert.equal(messages.filter(m => m.role === "user" && m.text === prompt).length, 1);
    assert.equal(messages.filter(m => m.role === "assistant" && m.text === answer).length, 1);
    t.diagnostic("ordinary isolated Codex terminal kept its original PID and accepted one queued follow-up");
    return;
  }
  const child = spawn(executable, ["app-server", "--stdio"], { cwd, env, windowsHide: true });
  const closed = once(child, "close");
  stop = async () => { child.kill(); await closed; };
  child.stderr.resume();
  const inbox = [];
  createInterface({ input: child.stdout }).on("line", line => {
    const m = JSON.parse(line);
    inbox.push(m);
  });
  async function waitFor(check, label) {
    for (let n = 0; n < 200; n++) {
      const found = inbox.find(check);
      if (found) return found;
      assert.equal(child.exitCode, null);
      await sleep(100);
    }
    assert.fail(label + ": " + inbox.map(x => x.method || x.id).slice(-20).join(","));
  }
  let seq = 0;
  async function rpc(method, params) {
    const id = ++seq;
    child.stdin.write(JSON.stringify({ id, method, params }) + "\n");
    const m = await waitFor(x => x.id === id, method);
    assert.ok(m.result, method);
    return m.result;
  }
  await rpc("initialize", { clientInfo: { name: "codex-tui", version: "0.0.1" } });
  child.stdin.write('{"method":"initialized"}\n');
  const { thread } = await rpc("thread/start", { cwd, modelProvider: "fixture", model: "gpt-5.4",
    approvalPolicy: "never", sandbox: "read-only", ephemeral: false });
  const threadId = thread.id;
  await rpc("turn/start", { threadId, input: [{ type: "text", text: "isolated first turn" }] });
  const completed = x => x.method === "turn/completed" && x.params.threadId === threadId;
  const first = await waitFor(completed, "first turn");
  assert.equal(first.params.turn.status, "completed");
  const history = createHistory({ codexHome: home });
  const target = { id: "codex:" + threadId, rawSessionId: threadId, agentId: "codex", cwd, codexHome: home };
  target.transcriptPath = await history.resolve(target);
  const metadata = JSON.parse(fs.readFileSync(target.transcriptPath, "utf8").split("\n")[0]).payload;
  target.codexOriginator = metadata.originator;
  assert.equal(target.codexOriginator, "codex-tui");
  assert.ok((await history.page(target)).messages.some(m => m.text === "first reply"));
  if (testJourney) {
    await runJourney(target);
  } else {
    const { thread: sibling } = await rpc("thread/start", { cwd, modelProvider: "fixture", model: "gpt-5.4",
      approvalPolicy: "never", sandbox: "read-only", ephemeral: false });
    assert.notEqual(sibling.id, threadId);
    await rpc("turn/start", { threadId: sibling.id, input: [{ type: "text", text: "isolated first turn" }] });
    const siblingCompleted = x => x.method === "turn/completed" && x.params.threadId === sibling.id;
    const siblingFirst = await waitFor(siblingCompleted, "sibling initial turn");
    assert.equal(siblingFirst.params.turn.status, "completed");
    const siblingTarget = { ...target, id: "codex:" + sibling.id, rawSessionId: sibling.id, transcriptPath: undefined };
    siblingTarget.transcriptPath = await history.resolve(siblingTarget);
    assert.notEqual(siblingTarget.transcriptPath, target.transcriptPath);
    const siblingBefore = (await history.page(siblingTarget)).messages;
    assert.ok(siblingBefore.some(m => m.text === "first reply"));
    await queueDirect(siblingTarget);
    await waitFor(x => completed(x) && x.params.turn.id !== first.params.turn.id, "queued turn");
    assert.deepEqual((await history.page(siblingTarget)).messages, siblingBefore);
    assert.equal(inbox.filter(siblingCompleted).length, 1);
    t.diagnostic("same-project sibling thread remained unchanged");
  }
  async function queueDirect(siblingTarget) {
    const delivery = createDelivery({ upstream: path.join(__dirname, "../.work/base/src"),
      queueOptions: { executableCandidates: [executable], env, homeDir: root,
        execFile(command, args, options, callback) {
          assert.equal(command, executable);
          assert.equal(options.env.CODEX_HOME, home);
          assert.deepEqual(args, ["queue", "--thread=" + threadId, "--message=" + prompt]);
          // The upstream adapter merges the parent environment. Replace that
          // merged environment here, keeping its executable and arguments intact.
          return execFile(command, args, { ...options, cwd, env }, callback);
        } } });
    const peers = [target, siblingTarget];
    const proof = await delivery.bind(target, peers);
    assert.ok(proof);
    assert.equal(await delivery.send(siblingTarget, peers, proof, prompt, async () => true), "failed");
    assert.equal(await delivery.send(target, peers, proof, prompt, async () => child.exitCode === null), "queued");
  }
  t.diagnostic("queue accepted the isolated thread");
  const second = await waitFor(x => completed(x) && x.params.turn.id !== first.params.turn.id, "queued turn");
  assert.equal(second.params.turn.status, "completed");
  assert.equal(received, 1);
  const messages = (await history.page(target)).messages;
  assert.ok(messages.some(m => m.role === "user" && m.text === prompt));
  assert.ok(messages.some(m => m.role === "assistant" && m.text === answer));
});
