"use strict";

const fs = require("node:fs/promises");
const path = require("node:path");
const os = require("node:os");
const { createHash, createHmac, randomBytes } = require("node:crypto");

const UUID = "[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}";
const MAX_LINE = 8 * 1024 * 1024;
const TOOL_LOOKBACK = 1024 * 1024;
const TOOL_LIMIT = 12;
const CURSOR_ANCHOR_BYTES = 512;
const toolKinds = new Map([
  ["exec_command", "command"], ["shell_command", "command"], ["Bash", "command"],
  ["Read", "read"], ["read_file", "read"], ["Write", "edit"], ["Edit", "edit"], ["apply_patch", "edit"],
  ["Grep", "search"], ["Glob", "search"], ["WebSearch", "search"], ["search", "search"],
]);
function check(ok) {
  if (!ok) throw Error("history_unavailable");
}

function local(value) {
  if (process.platform === "win32") {
    check(typeof value === "string");
    value = value.replace(/^\\\\\?\\(?=[a-z]:\\)/i, "");
    check(/^[a-z]:[\\/]/i.test(value) && !value.slice(2).includes(":"));
  }
  check(typeof value === "string" && path.isAbsolute(value) && !/^[\\/]{2}|[\0\r\n]/.test(value));
  return path.normalize(value);
}

async function discover(root, matches, depth) {
  const found = [];
  let remaining = 50000;
  async function visit(dir, level) {
    check(!(await fs.lstat(dir)).isSymbolicLink());
    for await (const entry of await fs.opendir(dir)) {
      check(--remaining >= 0);
      const file = path.join(dir, entry.name);
      if (entry.isDirectory() && level > 0 && (depth === 1 || /^\d{2,4}$/.test(entry.name))) {
        await visit(file, level - 1);
      }
      if (entry.isFile() && matches.test(entry.name)) found.push(file);
      check(found.length <= 1);
    }
  }
  await visit(root, depth);
  check(found.length === 1);
  return found[0];
}

async function locate(target, config) {
  const codex = target.agentId === "codex";
  check((codex || target.agentId === "claude-code") && !target.host && !target.wslDistro &&
    (!target.profileId || target.profileId === "local") && !target.codexClientEphemeral);
  const raw = target.rawSessionId || target.id;
  const uuid = codex ? raw.replace(/^codex:/, "") : raw;
  check(new RegExp("^" + UUID + "$", "i").test(uuid));
  const custom = codex && target.codexProfileId && target.codexProfileId !== "default";
  const home = local(codex ? (custom ? target.codexHome : config.codexHome) : config.claudeConfigDir);
  const hint = codex ? target.codexHome : target.claudeConfigDir;
  if (hint) check(!path.relative(home, local(hint)));
  const root = path.join(home, codex ? "sessions" : "projects");
  const matches = new RegExp((codex ? "^rollout-[0-9T-]+-" + uuid + "(?:_" + UUID + ")?" : "^" + uuid) +
    "\\.jsonl$", "i");
  const file = target.transcriptPath ? local(target.transcriptPath) : await discover(root, matches, codex ? 3 : 1);
  const parts = path.relative(root, file).split(path.sep);
  check(matches.test(parts.pop()) && parts.every(p => p && p !== ".." && !p.includes(":")));
  check(codex ? (parts.length <= 3 && parts.every(p => /^\d{2,4}$/.test(p))) : parts.length === 1);
  check(!path.relative(file, await fs.realpath(file)));
  const stat = await fs.lstat(file, { bigint: true });
  check(stat.isFile() && stat.nlink === 1n);
  return { file, uuid, codex, stat, cwd: local(target.cwd) };
}

async function read(handle, offset, size) {
  const data = Buffer.allocUnsafe(size);
  for (let n = 0; n < size;) {
    const { bytesRead } = await handle.read(data, n, size - n, offset + n);
    check(bytesRead);
    n += bytesRead;
  }
  return data;
}

function parse(data) {
  try { return JSON.parse(data.toString("utf8")); } catch { return null; }
}

async function verifyHeader(handle, info, size) {
  if (!info.codex) return;
  const chunks = [];
  for (let i = 0; i < Math.min(size, MAX_LINE); i += 65536) {
    const data = await read(handle, i, Math.min(size - i, 65536));
    const end = data.indexOf(10);
    if (end < 0) { chunks.push(data); continue; }
    const row = parse(Buffer.concat([...chunks, data.subarray(0, end)]));
    check(row?.type === "session_meta" && row.payload?.id === info.uuid &&
      !path.relative(local(row.payload.cwd), info.cwd));
    return;
  }
  check(false);
}

// Walk only the needed suffix. The unfinished last line stays invisible until its LF arrives.
async function* rows(handle, end, start = 0) {
  let parts = [], bytes = 0, complete = false;
  while (end > start) {
    const length = Math.min(end - start, 65536);
    end -= length;
    const data = await read(handle, end, length);
    let right = length;
    for (let i = length - 1; i >= -1; i--) {
      if (i !== -1 && data[i] !== 10) continue;
      bytes += right - i - 1;
      if (complete && bytes <= MAX_LINE) parts.push(data.subarray(i + 1, right));
      if (i === -1 && end) break;
      if (complete && bytes && bytes <= MAX_LINE) {
        const row = parse(parts.length === 1 ? parts[0] : Buffer.concat(parts.reverse()));
        if (row) yield { row, offset: end + i + 1 };
      }
      complete = true;
      right = i;
      bytes = 0;
      parts = [];
    }
  }
}

function mainClaudeRow(row, info) {
  return row.sessionId === info.uuid && !row.isSidechain && !row.isMeta && !row.isCompactSummary &&
    !row.toolUseResult && (row.type === "user" || row.type === "assistant") &&
    row.message?.role === row.type && (!row.cwd || !path.relative(local(row.cwd), info.cwd));
}

function extract(row, info) {
  let role, content, mirror = false;
  if (info.codex) {
    const p = row.payload;
    if (row.type === "session_meta") check(p?.id === info.uuid);
    if (row.type === "event_msg" && ["user_message", "agent_message"].includes(p?.type)) {
      mirror = true;
      role = p.type === "user_message" ? "user" : "assistant";
      content = p.message;
    } else if (row.type === "response_item" && p?.type === "message") {
      ({ role, content } = p);
    }
  } else {
    if (!mainClaudeRow(row, info)) return;
    role = row.type;
    content = row.message.content;
  }
  if (role !== "assistant" && role !== "user") return;
  if (Array.isArray(content)) {
    content = content.filter(b => b?.type === "text" ||
      (info.codex && b?.type === (role === "user" ? "input_text" : "output_text")))
      .map(b => b.text).filter(t => typeof t === "string").join("\n");
  }
  if (typeof content !== "string" || !content.trim() ||
      (role === "user" && /^\s*(?:# AGENTS\.md instructions for |<(?:environment_context|permissions instructions|local-command|command-name|system-reminder|turn_aborted|collaboration_mode|subagent_notification|task-notification|user_instructions)\b)/i.test(content))) return;
  const value = content.replace(/\r\n?/g, "\n").replace(/(?![\n\t])[\p{Cc}\p{Cf}]/gu, "");
  const text = value.slice(0, 4096).replace(/[\uD800-\uDBFF]$/, "");
  if (!text.trim() || !text.isWellFormed()) return;
  const at = Math.max(0, Date.parse(row.timestamp) || 0);
  return { mirror, value, message: { role, text, at, truncated: value.length > text.length } };
}

function toolCalls(row, info) {
  if (info.codex) {
    if (row.type === "response_item" && ["function_call", "custom_tool_call"].includes(row.payload?.type)) return [row.payload.name];
    return [];
  }
  if (row.type !== "assistant" || !mainClaudeRow(row, info) || !Array.isArray(row.message.content)) return [];
  return row.message.content.map(block => block?.type === "tool_use" ? block.name : null);
}

async function recentTools(handle, info, key, high, low) {
  const activity = [];
  for await (const { row, offset } of rows(handle, high, Math.max(0, high - TOOL_LOOKBACK, low - 1))) {
    const at = Date.parse(row.timestamp);
    if (!Number.isSafeInteger(at) || at < 0) continue;
    const calls = toolCalls(row, info);
    for (let index = calls.length - 1; index >= 0; index--) {
      const name = calls[index];
      if (typeof name !== "string" || !name || ["AskUserQuestion", "request_user_input"].includes(name)) continue;
      const kind = toolKinds.get(name) ?? "other";
      const id = createHash("sha256").update([key, offset, index, kind].join(":")).digest("hex").slice(0, 32);
      activity.unshift({ id, kind, at });
      if (activity.length === TOOL_LIMIT) return activity;
    }
  }
  return activity;
}

// Some Codex writers emit both forms next to one another. Preserve intentional repetitions.
async function* messages(handle, info, end) {
  let pending;
  for await (const { row, offset } of rows(handle, end)) {
    const item = extract(row, info);
    if (!item) continue;
    if (pending && item.mirror !== pending.mirror && item.message.role === pending.message.role &&
        item.value === pending.value) {
      yield { offset, message: item.mirror ? pending.message : item.message };
      pending = null;
    } else {
      if (pending) yield pending;
      pending = { ...item, offset };
    }
  }
  if (pending) yield pending;
}

function createHistory({
  codexHome = process.env.CODEX_HOME || path.join(os.homedir(), ".codex"),
  claudeConfigDir = process.env.CLAUDE_CONFIG_DIR || path.join(os.homedir(), ".claude"),
} = {}) {
  const secret = randomBytes(32);
  async function access(target, fn) {
    try {
      const info = await locate(target, { codexHome, claudeConfigDir });
      const handle = await fs.open(info.file, "r");
      try {
        const s = await handle.stat({ bigint: true });
        check(s.ino === info.stat.ino && s.dev === info.stat.dev && s.nlink === 1n);
        const size = Number(s.size);
        await verifyHeader(handle, info, size);
        const result = await fn(handle, info, size);
        const after = await fs.lstat(info.file, { bigint: true });
        check(after.ino === s.ino && after.dev === s.dev && after.size >= s.size &&
          !path.relative(info.file, await fs.realpath(info.file)));
        return result;
      } finally { await handle.close(); }
    } catch { throw Error("history_unavailable"); }
  }

  function page(target, { before, includeActivity = false } = {}) {
    return access(target, async (handle, info, size) => {
      const key = JSON.stringify([info.file, info.stat.ino.toString(), info.stat.birthtimeNs.toString(),
        target.id, target.sourcePid, info.cwd]);
      const cursor = async n => {
        const hex = n.toString(16).padStart(16, "0");
        // The bytes immediately before the boundary survive ordinary appends.
        // In-place rewrites can keep the inode, birth time and total size unchanged.
        const length = Math.min(n, CURSOR_ANCHOR_BYTES);
        const anchor = await read(handle, n - length, length);
        return hex + createHmac("sha256", secret).update(key + hex).update(anchor).digest("hex").slice(0, 32);
      };
      let end = size;
      if (before != null) {
        check(typeof before === "string" && /^[a-f0-9]{48}$/.test(before));
        end = parseInt(before.slice(0, 16), 16);
        check(Number.isSafeInteger(end) && end <= size && await cursor(end) === before);
      }
      const high = end;
      const result = { messages: [], before: null };
      let bytes = 128;
      for await (const { message, offset } of messages(handle, info, end)) {
        // A delayed mirror can supply a different timestamp for an already displayed turn.
        const id = createHash("sha256").update(key + offset + message.role + message.text).digest("hex").slice(0, 32);
        const item = { id, ...message };
        bytes += Buffer.byteLength(JSON.stringify(item)) + 1;
        if (result.messages.length === 50 || bytes > 40000) {
          result.before = await cursor(end);
          break;
        }
        result.messages.unshift(item);
        end = offset;
      }
      // Claude can flush an assistant row before the user row for the same turn.
      // Keep pagination anchored to byte offsets, independent of display order.
      if (!info.codex) result.messages.sort((a, b) => a.at - b.at);
      if (includeActivity) result.activity = await recentTools(handle, info, key, high, result.before === null ? 0 : end);
      if (before != null) check(await cursor(high) === before);
      return result;
    });
  }
  return { page, resolve: target => access(target, (_, info) => info.file) };
}

module.exports = { createHistory };
