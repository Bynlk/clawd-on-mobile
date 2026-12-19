"use strict";

const fs = require("node:fs");
const http = require("node:http");
const path = require("node:path");
const { randomBytes, X509Certificate } = require("node:crypto");
const { readDesktopRelay, readPhoneRelay } = require("./desktop-config");
const { readRegular } = require("./files");
const { writeProfiles } = require("./provision");
const { host, digest } = require("./server");
const { validPort } = require("./client");

function credential(file) {
  const data = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(readRegular(file, 2048)));
  if (data?.version !== 1 || Object.keys(data).length !== 4 || !["login", "invite"].includes(data.kind) ||
      typeof data.manager !== "string" || !/^[a-f0-9]{32}$/.test(data.manager) ||
      typeof data.secret !== "string" || !/^[a-f0-9]{64}$/.test(data.secret)) throw Error("Invalid credential");
  return data;
}

function request(port, token, input) {
  if (!validPort(port) || token.kind !== (input.op === "enroll" ? "invite" : "login")) {
    return Promise.reject(Error("Invalid credential or port"));
  }
  return new Promise((resolve, reject) => {
    const body = JSON.stringify(input);
    const req = http.request({ host, port, method: "POST", path: "/api", agent: false,
      signal: AbortSignal.timeout(8000), headers: {
        Origin: "http://" + host + ":" + port, Authorization: "Bearer " + token.secret,
        "X-Clawd-Manager": token.manager, "Content-Type": "application/json", "Content-Length": Buffer.byteLength(body),
      } }, async res => {
      try {
        const chunks = [];
        let bytes = 0;
        for await (const chunk of res) {
          if ((bytes += chunk.length) > 131072) throw Error("Too large");
          chunks.push(chunk);
        }
        const data = JSON.parse(Buffer.concat(chunks));
        if (res.statusCode === 200) resolve(data);
        else reject(Error(({ 403: "denied", 409: "capacity", 429: "limited" })[res.statusCode] ?? "invalid"));
      } catch { reject(Error("Management unavailable")); }
    });
    req.once("error", () => reject(Error("Management unavailable")));
    req.end(body);
  });
}

function encode(value) { return JSON.stringify(value, null, 2) + "\n"; }

function privateCertificate(pem, fingerprint, address) {
  const leaf = new X509Certificate(pem);
  if (leaf.fingerprint256.replaceAll(":", "").toLowerCase() !== fingerprint || !leaf.checkIP(address) ||
      leaf.subject !== leaf.issuer || !leaf.verify(leaf.publicKey)) throw Error("Invalid relay certificate");
  return leaf;
}

async function refreshProfiles(port, token, desktopFile, phoneFile, destination) {
  const desktop = readDesktopRelay(desktopFile);
  const phone = readPhoneRelay(phoneFile);
  if (desktop.hostname !== phone.host || desktop.port !== phone.port || desktop.route !== phone.route ||
      desktop.fingerprint !== phone.fingerprint || !desktop.ca) throw Error("Mismatched profiles");
  privateCertificate(desktop.ca, desktop.fingerprint, desktop.hostname);
  const { id, host, port: relayPort, ca, fingerprint } = await request(port, token, { op: "refresh", id: desktop.route,
    offerDigest: digest(desktop.secret).toString("hex"), dialDigest: digest(phone.dialSecret).toString("hex") });
  if (id !== phone.route || host !== phone.host || relayPort !== phone.port) throw Error("Wrong endpoint");
  const current = privateCertificate(ca, fingerprint, host);
  if (Date.parse(current.validFrom) > Date.now() || Date.parse(current.validTo) <= Date.now()) throw Error("Invalid date");
  const endpoint = { version: 1, host, port: relayPort, route: id, fingerprint };
  writeProfiles(destination, new Map([
    ["desktop.json", encode({ ...endpoint, offerSecret: desktop.secret, caFile: "desktop-ca.pem" })],
    ["desktop-ca.pem", current.toString()], ["android.json", encode({ ...phone, fingerprint })],
  ]));
  return fingerprint;
}

async function main([address, op, file, ...args]) {
  const port = Number(address);
  const sizes = { list: 0, invite: 1, enroll: 2, cancel: 1, remove: 1, disable: 1, add: 3, refresh: 3 };
  if (!validPort(port) || !file || !Object.hasOwn(sizes, op) || args.length !== sizes[op] || args.some(arg => !arg)) {
    console.error("Usage: node companion/relay/manage-client.js <port> <action> <credential-file> [action arguments]");
    process.exitCode = 2;
    return;
  }
  const token = credential(file);
  if (op === "enroll") {
    if (token.kind !== "invite") throw Error();
    const secret = randomBytes(32).toString("hex");
    // Keep the new credential even if the success response is lost. Check with list before retrying.
    fs.writeFileSync(args[1], encode({ ...token, kind: "login", secret }), { flag: "wx", mode: 0o600, flush: true });
    await request(port, token, { op, name: args[0], secret });
  } else if (op === "invite") {
    const fd = fs.openSync(args[0], "wx", 0o600);
    try {
      const { invite, expires } = await request(port, token, { op });
      fs.writeFileSync(fd, encode(invite));
      fs.fsyncSync(fd);
      console.log("Expires " + new Date(expires).toISOString());
    } finally { fs.closeSync(fd); }
  } else if (op === "add") {
    const [label, pin, destination] = args;
    if (fs.existsSync(destination) || !fs.statSync(path.dirname(path.resolve(destination))).isDirectory()) throw Error();
    const { desktop, android, ca } = await request(port, token, { op, label, pin });
    writeProfiles(destination, new Map([["desktop.json", encode(desktop)], ["android.json", encode(android)], ["desktop-ca.pem", ca]]));
  } else if (op === "refresh") {
    console.log("SHA-256 " + await refreshProfiles(port, token, ...args));
  } else if (op === "list") {
    console.log(encode(await request(port, token, { op })));
    return;
  } else {
    await request(port, token, { op, id: args[0] });
  }
  console.log("Management action completed");
}

if (require.main === module) main(process.argv.slice(2)).catch(error => {
  const category = ["denied", "capacity", "limited", "invalid"].includes(error.message) ? error.message : "unavailable";
  console.error("Management error: " + category + ". Check account and route state before retrying.");
  process.exitCode = 1;
});
module.exports = { credential, request, refreshProfiles };
