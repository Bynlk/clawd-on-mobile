"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { createClaude } = require("../host/claude");

function fixture() {
  const rawSessionId = "aa064aef-9497-414a-b36a-2b57fb1e1f59";
  const target = { id: rawSessionId, rawSessionId, cwd: "D:\\test", agentPid: 14, agentId: "claude-code",
    state: "idle", badge: "done", profileId: "local", claudeEntrypoint: "cli" };
  const others = [target, { id: "other", agentPid: 15 }];
  const session = { pid: 14, sessionId: rawSessionId, cwd: target.cwd, status: "idle", entrypoint: "cli",
    procStart: "134419967923706610", kind: "interactive" };
  const adapter = { requiresFocus: false, requiresMappedAgentPid: true, deliver: async () => assert.fail() };
  const options = { adapter, claudeConfigDir: "D:\\profile", platform: "win32",
    inspectProcess: async () => session.procStart, readRegistry: async () => session };
  return { target, others, session, adapter, options, text: "继续下一步", validate: async () => true };
}

test("Claude fails closed on nonlocal, ambiguous, inactive and reused targets", async () => {
  const { target, others, session, adapter, options } = fixture();
  const { bind } = createClaude(options);
  assert.ok(await bind(target, others));
  for (const patch of [{ headless: true }, { profileId: "ssh" }, { host: "remote" }, { wslDistro: "test" },
    { agentId: "unknown" }, { agentPid: 0xffffffff }, { agentPid: null }, { cwd: "D:\\other" },
    { badge: "interrupted" }, { state: "notification" }, { lastEvent: { rawEvent: "PermissionRequest" } },
    { rawSessionId: "default" }, { claudeEntrypoint: "claude-desktop" }, { pidReachable: false }]) {
    assert.equal(await bind({ ...target, ...patch }, others), null);
  }
  assert.equal(await bind(target, []), null);
  assert.equal(await bind(target, [...others, { ...target, id: "duplicate" }]), null);
  for (const patch of [{ status: "busy" }, { kind: "headless" }, { entrypoint: "sdk" },
    { pid: 45 }, { sessionId: "other" }, { procStart: "134419967923706611" }]) {
    const candidate = createClaude({ ...options, readRegistry: async () => ({ ...session, ...patch }) });
    assert.equal(await candidate.bind(target, others), null);
  }
  for (const patch of [{ platform: "linux" }, { inspectProcess: async () => null },
    { inspectProcess: async () => { throw Error("menu"); } }, { adapter: { ...adapter, requiresFocus: true } }]) {
    assert.equal(await createClaude({ ...options, ...patch }).bind(target, others), null);
  }
});

test("Claude rejects commands, control text, stale processes and lost permission before input", async () => {
  const f = fixture();
  const { bind, deliver } = createClaude(f.options);
  f.proof = await bind(f.target, f.others);
  let calls = 0;
  f.adapter.deliver = async p => {
    calls++;
    assert.equal(await p.validateBeforeInput(), false);
    return { status: "failed" };
  };
  for (const text of ["", "\n", "a\tb", "abc\u2028test", " \u202e", " /exit", "!pwd", "?help", "x\\", "中".repeat(4001)]) {
    assert.equal(await deliver({ ...f, text }), "failed");
  }
  assert.equal(calls, 0);
  let count = 0;
  assert.equal(await deliver({ ...f, validate: async () => ++count === 1 }), "failed");
  assert.equal(calls, 1);
  f.session.procStart = "134419967923706612";
  assert.equal(await deliver(f), "failed");
  assert.equal(calls, 1);
});

test("Claude preserves uncertain receipts and blocks other agents in the same console", async () => {
  const f = fixture();
  const { bind, deliver } = createClaude(f.options);
  f.proof = await bind(f.target, f.others);
  for (const [result, expected] of [
    [{ status: "sent_with_enter", delivered: true, autoEnter: true }, "queued"],
    [{ errorClass: "console_ambiguous" }, "failed"],
    [{ errorClass: "partial_console_write" }, "unknown"],
    [{ errorClass: "console_input_result_unknown" }, "unknown"]
  ]) {
    let verified = false;
    f.adapter.deliver = async p => {
      assert.equal(p.promptText, f.text);
      assert.deepEqual(p.entry, { agentPid: 14 });
      assert.deepEqual(p.otherSessionAgentPids, [15]);
      assert.deepEqual(await p.validateBeforeInput(), { ok: true, otherSessionAgentPids: [15] });
      verified = true;
      return result;
    };
    assert.equal(await deliver(f), expected);
    assert.ok(verified);
  }
});

// Explicit opt-in. Python supplies a hidden, private Windows console, never an
// existing console. Only this process and this generated UUID may receive input.
test("isolated Windows Claude accepts a line in the existing CLI using a loopback fake API", {
  skip: process.platform !== "win32" || process.env.COMPANION_CLAUDE_SMOKE !== "1", timeout: process.env.COMPANION_CHAT_JOURNEY ? 200000 : 30000
}, async t => {
  const fs = require("node:fs");
  const path = require("node:path");
  const { spawn } = require("node:child_process");
  const { once } = require("node:events");
  const { randomUUID } = require("node:crypto");
  const { setTimeout: sleep } = require("node:timers/promises");
  const { createWindowsConsoleInputDeliveryAdapter } = require("../.work/base/src/windows-console-input");
  const exe = path.join(process.env.APPDATA, "npm/node_modules/@anthropic-ai/claude-code/bin/claude.exe");
  const root = fs.mkdtempSync(path.join(__dirname, "../.work/claude-smoke-"));
  let shutdown;
  t.after(async () => {
    await shutdown?.();
    fs.rmSync(root, { force: true, recursive: true, maxRetries: 5 });
  });
  const uuid = randomUUID();
  const text = "isolated smoke " + uuid;
  const reply = "local reply " + uuid;
  const server = require("node:http").createServer((req, res) => {
    req.resume();
    const message = { id: "msg_smoke", type: "message", model: "claude-opus-4-6", role: "assistant",
      content: [], usage: { input_tokens: 1, output_tokens: 1 }, stop_reason: null, stop_sequence: null };
    const events = [
      { type: "message_start", message },
      { type: "content_block_start", index: 0, content_block: { type: "text", text: "" } },
      { type: "content_block_delta", index: 0, delta: { type: "text_delta", text: reply } },
      { type: "content_block_stop", index: 0 },
      { type: "message_delta", delta: { stop_reason: "end_turn", stop_sequence: null }, usage: message.usage },
      { type: "message_stop" }
    ];
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(events.map(e => "event: " + e.type + "\ndata: " + JSON.stringify(e) + "\n\n").join(""));
  });
  server.listen(0, "127.0.0.1");
  await once(server, "listening");
  t.after(() => server.close());
  fs.writeFileSync(path.join(root, ".claude.json"), JSON.stringify({
    hasCompletedOnboarding: true, theme: "dark", customApiKeyResponses: { approved: ["fake-only"] },
    projects: { [root.replaceAll("\\", "/")]: { hasTrustDialogAccepted: true } }
  }));
  const script = `
import subprocess,sys,os
st=subprocess.STARTUPINFO()
st.dwFlags|=subprocess.STARTF_USESHOWWINDOW
st.wShowWindow=0
proc=subprocess.Popen([sys.argv[1],"--session-id",sys.argv[2],"--tools","","--setting-sources","user","--strict-mcp-config"],startupinfo=st,creationflags=subprocess.CREATE_NEW_CONSOLE)
try:
 print(proc.pid,flush=True)
 sys.stdin.readline()
finally:
 proc.kill()
 proc.wait()
`;
  const python = require("node:child_process").execFileSync("python", ["-I", "-c", "import sys; print(sys.executable)"], { windowsHide: true, encoding: "utf8" }).trim();
  const child = spawn(python, ["-I", "-c", script, exe, uuid], {
    windowsHide: true, cwd: root,
    env: { SystemRoot: process.env.SystemRoot, PATH: path.join(process.env.SystemRoot, "System32"),
      HOME: root, USERPROFILE: root, APPDATA: root, LOCALAPPDATA: root, CLAUDE_CONFIG_DIR: root, TEMP: root, TMP: root,
      ANTHROPIC_BASE_URL: "http://127.0.0.1:" + server.address().port, ANTHROPIC_API_KEY: "fake-only",
      CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: "1", DISABLE_AUTOUPDATER: "1" }
  });
  const closed = once(child, "close");
  shutdown = async () => { child.stdin.end(); await closed; };
  const pid = await Promise.race([once(child.stdout, "data").then(([chunk]) => Number(chunk)), closed.then(() => 0)]);
  assert.ok(pid > 0);
  const target = { id: uuid, rawSessionId: uuid, agentId: "claude-code", agentPid: pid,
    state: "idle", badge: "done", cwd: root };
  const cli = createClaude({ adapter: createWindowsConsoleInputDeliveryAdapter(), claudeConfigDir: root });
  const others = [target];
  let proof;
  for (let n = 0; n < 8 && !proof; n++) {
    await sleep(500);
    proof = await cli.bind(target, others);
  }
  assert.ok(proof);
  assert.equal(await cli.deliver({ target, others, proof, text, validate: async () => child.exitCode === null }), "queued");
  for (let n = 0; n < 40; n++) {
    await sleep(200);
    const projects = path.join(root, "projects");
    if (!fs.existsSync(projects)) continue;
    for (const dir of fs.readdirSync(projects)) {
      const file = path.join(projects, dir, uuid + ".jsonl");
      if (!fs.existsSync(file)) continue;
      const log = fs.readFileSync(file, "utf8");
      if (!log.includes(text) || !log.includes(reply)) continue;
      const history = require("../host/history").createHistory({ claudeConfigDir: root });
      assert.deepEqual((await history.page(target)).messages.map(m => m.text), [text, reply]);
      await sleep(1200);
      assert.ok(await cli.bind(target, others), "Claude ready for second prompt");
      if (process.env.COMPANION_CHAT_JOURNEY === "1") {
        const run = spawn("pwsh.exe", ["-NoProfile", "-File", path.join(__dirname, "lan-journey.ps1")], {
          env: { ...process.env, CLAWD_TEST_CLAUDE: JSON.stringify(target) },
          windowsHide: true, stdio: "inherit",
        });
        assert.equal((await once(run, "close"))[0], 0);
        assert.equal(fs.readFileSync(file, "utf8").split("isolated mobile followup").length, 2);
      }
      return;
    }
  }
  assert.fail("The isolated transcript did not receive the fake reply");
});
