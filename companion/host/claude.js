"use strict";

const { execFile } = require("node:child_process");
const { promisify } = require("node:util");
const fs = require("node:fs/promises");
const path = require("node:path");
const os = require("node:os");
const { createHash } = require("node:crypto");

// Only the foreground input row and its two separators are inspected inside
// the helper. No console text, command line or peer token crosses into the host.
const probe = String.raw`
$ErrorActionPreference = 'Stop'
Add-Type @"
using System;
using System.Runtime.InteropServices;
public static class Prompt {
  [DllImport("kernel32")] static extern bool FreeConsole();
  [DllImport("kernel32")] static extern bool AttachConsole(uint pid);
  [DllImport("kernel32", CharSet=CharSet.Unicode)] static extern IntPtr CreateFileW(string n,uint a,uint s,IntPtr b,uint d,uint f,IntPtr t);
  [DllImport("kernel32")] static extern bool CloseHandle(IntPtr h);
  [DllImport("kernel32")] static extern bool GetConsoleScreenBufferInfo(IntPtr h,[Out] short[] info);
  [DllImport("kernel32")] static extern bool GetNumberOfConsoleInputEvents(IntPtr h,out uint n);
  [DllImport("kernel32")] static extern bool GetConsoleMode(IntPtr h,out uint mode);
  [DllImport("kernel32", CharSet=CharSet.Unicode)] static extern bool ReadConsoleOutputCharacterW(IntPtr h,[Out] char[] buf,uint n,int xy,out uint read);
  static string Row(IntPtr h,int y,int width) {
    char[] chars = new char[width];
    uint n;
    if (!ReadConsoleOutputCharacterW(h,chars,(uint)width,y << 16,out n) || n != width) throw new Exception();
    return new string(chars).TrimEnd(' ',(char)0xa0);
  }
  public static bool Empty(uint pid) {
    FreeConsole();
    if (!AttachConsole(pid)) return false;
    var output = CreateFileW("CONOUT$",0x80000000,3,IntPtr.Zero,3,0,IntPtr.Zero);
    var input = CreateFileW("CONIN$",0x80000000,3,IntPtr.Zero,3,0,IntPtr.Zero);
    try {
      short[] info = new short[11];
      uint n,mode;
      if (!GetConsoleScreenBufferInfo(output,info) || !GetConsoleMode(input,out mode) || (mode & 6) != 0) return false;
      int width = info[0], y = info[3];
      if (width < 20 || width > 1024 || info[2] != 2 || y <= info[6] || y >= info[8]) return false;
      string line = new string((char)0x2500,width);
      string prompt = Row(output,y,width);
      return (prompt == ">" || prompt == "\u276f") && Row(output,y-1,width) == line && Row(output,y+1,width) == line
         && GetNumberOfConsoleInputEvents(input,out n) && n == 0;
    } finally { CloseHandle(input); CloseHandle(output); FreeConsole(); }
  }
}
"@
$p = Get-Process -Id ([int]$env:COMPANION_PID)
if ($p.ProcessName -cne 'claude' -or ![Prompt]::Empty($p.Id) -or $p.HasExited) { exit 1 }
[Console]::Out.Write($p.StartTime.ToFileTimeUtc().ToString())
`;

async function inspect(pid) {
  const { SystemRoot, TEMP, TMP } = process.env;
  const exe = path.win32.join(SystemRoot, "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
  const { stdout } = await promisify(execFile)(exe, ["-NoProfile", "-NonInteractive", "-Command", probe], {
    env: { SystemRoot, TEMP, TMP, COMPANION_PID: String(pid) },
    windowsHide: true, timeout: 2000, maxBuffer: 4096
  });
  return stdout.trim();
}

async function registry(root, pid) {
  const file = path.join(root, "sessions", pid + ".json");
  if (path.relative(file, await fs.realpath(file))) return null;
  const stat = await fs.lstat(file);
  if (!stat.isFile() || stat.nlink !== 1 || stat.size > 65536) return null;
  return JSON.parse(await fs.readFile(file, "utf8"));
}

const local = s => typeof s === "string" && /^[a-z]:[\\/]/i.test(s) && !/[:\p{Cc}]/u.test(s.slice(2));
const pidOk = n => Number.isInteger(n) && n > 0 && n < 0x7fffffff;
const uuid = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i;

function createClaude({ adapter, platform = process.platform, inspectProcess = inspect, readRegistry = registry,
  claudeConfigDir = process.env.CLAUDE_CONFIG_DIR || path.join(os.homedir(), ".claude"), getPeers } = {}) {
  async function bind(t, others) {
    try {
      const pid = t.agentPid;
      if (platform !== "win32" || adapter?.requiresFocus !== false || adapter.requiresMappedAgentPid !== true ||
          typeof adapter.deliver !== "function" || !pidOk(pid) || t.agentId !== "claude-code" ||
          t.state !== "idle" || t.badge !== "done" || t.headless || t.host || t.wslDistro ||
          (t.profileId && t.profileId !== "local") || (t.claudeEntrypoint && t.claudeEntrypoint !== "cli") ||
          ["webui", "wsl"].includes(t.platform) || t.pidReachable === false ||
          ["PermissionRequest", "Elicitation"].includes(t.lastEvent?.rawEvent) ||
          !local(t.cwd) || !local(claudeConfigDir) || !uuid.test(t.rawSessionId) ||
          (t.claudeConfigDir && path.win32.relative(claudeConfigDir, t.claudeConfigDir))) return null;
      const same = others.filter(s => s.agentPid === pid);
      if (same.length !== 1 || same[0].id !== t.id) return null;
      // Establish ownership before inspecting the console. Check again after
      // the asynchronous OS probe in case the CLI switched threads or state.
      const matches = r => r?.pid === pid && r.sessionId === t.rawSessionId && r.status === "idle" &&
        r.kind === "interactive" && r.entrypoint === "cli" && local(r.cwd) && !path.win32.relative(r.cwd, t.cwd);
      const record = await readRegistry(claudeConfigDir, pid);
      if (!matches(record) || !/^[1-9]\d{16,18}$/.test(record.procStart)) return null;
      const start = await inspectProcess(pid);
      if (record.procStart !== start) return null;
      const current = await readRegistry(claudeConfigDir, pid);
      if (!matches(current) || current.procStart !== start) return null;
      return createHash("sha256").update(JSON.stringify([t.id, t.rawSessionId, t.cwd, pid, start])).digest("hex");
    } catch { return null; }
  }

  async function deliver({ target, others, proof, text, validate }) {
    if (!proof || typeof text !== "string" || !text.trim() || !text.isWellFormed() || text.length > 4000 ||
        /[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/u.test(text) || /^[\/!?#@]/.test(text.trimStart()) || text.endsWith("\\")) return "failed";
    const blocked = peers => peers.map(s => s.agentPid).filter(pid => pidOk(pid) && pid !== target.agentPid);
    let accepted = false;
    try {
      if (await bind(target, others) !== proof || await validate() !== true) return "failed";
      const result = await adapter.deliver({
        entry: { agentPid: target.agentPid }, promptText: text, otherSessionAgentPids: blocked(others),
        async validateBeforeInput() {
          const peers = getPeers ? getPeers() : others;
          if (await bind(target, peers) !== proof || await validate() !== true) return false;
          accepted = true;
          return { ok: true, otherSessionAgentPids: blocked(peers) };
        }
      });
      if (accepted && result?.status === "sent_with_enter" && result.delivered === true && result.autoEnter === true) return "queued";
      if (!accepted || ["target_left_console", "console_ambiguous", "console_open_failed", "attach_console_failed",
        "console_process_list_failed", "console_process_list_unstable", "peer_pid_overflow"].includes(result?.errorClass)) return "failed";
      return "unknown";
    } catch { return accepted ? "unknown" : "failed"; }
  }
  return { bind, deliver };
}

// A status hook can replace the desktop row while the original approval remains
// pending. Only the same Windows process and its interactive registry may follow it.
function approvalProcessIdentity(query, root = process.env.CLAUDE_CONFIG_DIR || path.join(os.homedir(), ".claude")) {
  const sync = require("node:fs");
  return runtime => {
    try {
      const pid = runtime.agentPid;
      if (!pidOk(pid) || !local(root) || !local(runtime.cwd) || !uuid.test(runtime.rawSessionId) ||
          (runtime.claudeConfigDir && path.win32.relative(root, runtime.claudeConfigDir))) return null;
      const file = path.join(root, "sessions", pid + ".json");
      if (path.relative(file, sync.realpathSync.native(file))) return null;
      const stat = sync.lstatSync(file);
      if (!stat.isFile() || stat.nlink !== 1 || stat.size > 65536) return null;
      const record = JSON.parse(sync.readFileSync(file, "utf8"));
      if (record.pid !== pid || record.kind !== "interactive" || record.entrypoint !== "cli" ||
          record.sessionId !== runtime.rawSessionId || !local(record.cwd) || path.win32.relative(record.cwd, runtime.cwd) ||
          typeof record.procStart !== "string" || !/^[1-9]\d{16,18}$/.test(record.procStart)) return null;
      const processInfo = query(pid);
      if (!processInfo?.ok || processInfo.pid !== pid || processInfo.name !== "claude.exe") return null;
      const { high, low } = processInfo.creationTime;
      const stamp = ((BigInt(high) << 32n) | BigInt(low)).toString();
      return stamp === record.procStart ? stamp : null;
    } catch { return null; }
  };
}

module.exports = { createClaude, approvalProcessIdentity };
