"use strict";

const assert = require("node:assert/strict");
const { spawn } = require("node:child_process");
const { once } = require("node:events");
const { setTimeout: sleep } = require("node:timers/promises");
const fs = require("node:fs");
const path = require("node:path");
const { createHistory } = require("../host/history");

async function startCodexTerminal({ executable, cwd, home, env, initialReply, control }) {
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
  control.stop = async () => { cli.stdin.end(); await stopped; };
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
    return (await history.page(target)).messages.some(m => m.text === initialReply);
  }, "initial interactive turn was not logged");
  return { target, history, until, alive: () => { process.kill(pid, 0); return cli.exitCode === null; } };
}

module.exports = { startCodexTerminal };
