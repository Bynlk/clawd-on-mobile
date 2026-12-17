"use strict";

const fs = require("node:fs");
const path = require("node:path");
const { randomBytes } = require("node:crypto");

// Only the browser process can access safeStorage. Never put this secret in argv, logs or renderer state.
function profileKey(dir, storage) {
  if (!storage.isEncryptionAvailable() || storage.getSelectedStorageBackend?.() === "basic_text") {
    throw Error("Secure storage unavailable");
  }
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  const file = path.join(dir, "identity.key");
  if (!fs.existsSync(file)) {
    if (fs.existsSync(path.join(dir, "lan.json"))) throw Error("Missing desktop key");
    const key = randomBytes(32).toString("hex");
    fs.writeFileSync(file, storage.encryptString(key), { mode: 0o600, flag: "wx", flush: true });
  }
  const raw = storage.decryptString(fs.readFileSync(file));
  if (!/^[a-f0-9]{64}$/.test(raw)) throw Error("Invalid desktop key");
  return raw;
}

module.exports = { profileKey };
