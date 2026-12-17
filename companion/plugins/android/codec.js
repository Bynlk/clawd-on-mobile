"use strict";

const { createCipheriv, createDecipheriv, randomBytes } = require("node:crypto");
const domain = Buffer.from("clawd-companion/lan-profile/1");

function profileCodec(hex) {
  const key = Buffer.from(hex, "hex");
  if (key.length !== 32) throw Error("Invalid key");
  return {
    encode(json) {
      const iv = randomBytes(12);
      const cipher = createCipheriv("aes-256-gcm", key, iv);
      cipher.setAAD(domain);
      const ciphertext = Buffer.concat([cipher.update(json, "utf8"), cipher.final()]);
      return Buffer.concat([iv, cipher.getAuthTag(), ciphertext]).toString("base64");
    },
    decode(raw) {
      const data = Buffer.from(raw, "base64");
      const cipher = createDecipheriv("aes-256-gcm", key, data.subarray(0, 12));
      cipher.setAAD(domain);
      cipher.setAuthTag(data.subarray(12, 28));
      return Buffer.concat([cipher.update(data.subarray(28)), cipher.final()]).toString("utf8");
    },
  };
}

module.exports = { profileCodec };
