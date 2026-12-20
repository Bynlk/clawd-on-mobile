"use strict";

const fs = require("node:fs");
const path = require("node:path");

const segment = /^[\p{L}\p{N}][\p{L}\p{N} _.-]*$/u;
const sensitive = /^(?:id_rsa|credentials?|secrets?)(?:[._ -]|$)|\.(?:pem|key|p12|pfx|jks)$/i;
const samePath = (a, b) => process.platform === "win32" ? a.toLowerCase() === b.toLowerCase() : a === b;

function explainRead(entry, runtime, versions) {
  const input = entry.toolInput;
  const file = input?.file_path;
  const cwd = runtime?.cwd;
  if (entry.toolName !== "Read" || entry.interaction?.intent !== "tool-approval" ||
    entry.interaction.capabilities?.allowDeny !== true
    || !input || Object.keys(input).length !== 1 || typeof file !== "string" || typeof cwd !== "string"
    || !path.isAbsolute(file) || !path.isAbsolute(cwd) || file.length > 4096 || cwd.length > 4096
    || !file.isWellFormed() || /[\p{Cc}\p{Cf}]/u.test(file)
    || file.split(/[\\/]/).some(part => part === "." || part === "..")) return null;
  // On Windows a UNC/device path or an alternate stream is outside the local workspace.
  if (process.platform === "win32" && (!/^[a-z]:[\\/]/i.test(file) || !/^[a-z]:[\\/]/i.test(cwd))) return null;
  const root = path.resolve(cwd);
  const target = path.resolve(file);
  const relative = path.relative(root, target);
  const parts = relative.split(path.sep);
  if (!relative || relative.length > 240 || path.isAbsolute(relative) ||
    parts.some(part => !segment.test(part) || sensitive.test(part))) return null;
  try {
    if (!samePath(fs.realpathSync.native(root), root) || !samePath(fs.realpathSync.native(target), target)) return null;
    const stat = fs.lstatSync(target, { bigint: true });
    if (!stat.isFile()) return null;
    if (versions) {
      // A display path alone cannot distinguish a save or replacement while
      // the desktop confirmation or mobile card is open. Keep metadata local.
      const version = [target, stat.dev, stat.ino, stat.size, stat.mtimeNs, stat.ctimeNs].join("\0");
      if (versions.has(entry) && versions.get(entry) !== version) return null;
      versions.set(entry, version);
    }
  } catch { return null; }
  return { tool: "Read", detail: parts.join("/") };
}

module.exports = { explainRead };
