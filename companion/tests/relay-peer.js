"use strict";

const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const readline = require("node:readline");
const { setTimeout: delay } = require("node:timers/promises");
const { createLan } = require("../plugins/android/lan");
const { connectRelay } = require("../relay/client");
const { createRelay, digest, host } = require("../relay/server");
const { relayCertificate } = require("./relay-certificate");

async function main() {
  const base = path.join(__dirname, "../.work");
  fs.mkdirSync(base, { recursive: true });
  const dir = fs.mkdtempSync(path.join(base, "relay-peer-"));
  const lan = createLan({ dir, allowLoopback: true, requestChat: input => ({ ok: true, before: null, messages: [{
    id: "a".repeat(32), role: "assistant", text: input.relay === true ? "Relay history" : "Direct history", at: 42, truncated: false,
  }] }), requestNoticeState: () =>
    ({ ok: true, items: [{ id: "one", activity: "attention" }] }) });
  const cert = relayCertificate();
  const relay = createRelay(cert);
  const route = crypto.randomBytes(16).toString("hex");
  const [offer, dial] = Array.from({ length: 2 }, () => crypto.randomBytes(32).toString("hex"));
  try {
    relay.addRoute(route, { offerDigest: digest(offer).toString("hex"), dialDigest: digest(dial).toString("hex") });
    const port = await relay.listen();
    await lan.start(host);
    const accept = lan.relayAcceptor();
    const acceptNotices = lan.relayAcceptor(true);
    let acceptHistory;
    const pin = new crypto.X509Certificate(cert.cert).fingerprint256.replaceAll(":", "").toLowerCase();
    const { text } = (await lan.invite()).invite;
    console.log(JSON.stringify({ port, pin, route, secret: dial, invite: text }));
    for await (const action of readline.createInterface({ input: process.stdin })) {
      const current = lan.snapshot().devices[0];
      const phone = current?.id;
      switch (action) {
      case "grant":
        lan.setSessions([{ id: "relay-one", title: "Isolated relay summary", project: "Synthetic", agent: "Codex",
          updatedAtMillis: 42 }]);
        lan.grant(phone, true);
        break;
      case "deny":
        lan.grant(phone, false);
        break;
      case "activity":
        lan.activity(phone, true);
        break;
      case "denyActivity":
        lan.activity(phone, false);
        break;
      case "grantHistory":
      case "denyHistory":
        lan.shareRelayHistory(phone, "relay-one", action === "grantHistory", current?.relayLease);
        break;
      case "arm":
      case "armNotices":
      case "armHistory": {
        const use = action === "arm" ? accept : action === "armNotices" ? acceptNotices :
          (acceptHistory ??= lan.relayAcceptor(false, true));
        connectRelay({ port, route, role: "offer", secret: offer, ca: cert.cert, fingerprint: pin })
          .then(socket => {
            if (!use(socket)) socket.destroy();
          }).catch(() => {});
        await delay(100);
        break;
      }
      case "revoke":
        relay.revoke(route);
        break;
      default:
        throw new Error("Unknown test command");
      }
      console.log("ok");
    }
  } finally {
    await relay.close();
    await lan.stop();
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

main().catch(() => { process.exitCode = 1; });
