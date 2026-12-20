"use strict";

const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { execFileSync, spawn } = require("node:child_process");
const { randomBytes, randomUUID, createHash } = require("node:crypto");
const { once } = require("node:events");
const { setTimeout: delay } = require("node:timers/promises");
const { dialog } = require("electron");
const { reply } = require("./claude-read-model");

function testPhone(file, pin) {
  const env = process.env;
  const data = execFileSync(env.CLAWD_TEST_JAVA, ["-Djava.awt.headless=true", "-cp", env.CLAWD_TEST_ZXING,
    path.join(__dirname, "ReadPairing.java"), file], { windowsHide: true, encoding: "utf8", timeout: 12000 });
  const { host, port, pin: expected, token } = JSON.parse(data);
  assert.equal(expected, pin);
  return connectTestPhone({ host, port, pin, token });
}

function connectTestPhone({ host, port, pin, token }) {
  const key = randomBytes(32).toString("hex");
  return async (op, args = {}) => {
    const socket = require("node:tls").connect({ host, port, rejectUnauthorized: false });
    try {
      socket.setTimeout(5000, () => socket.destroy(Error("LAN timeout")));
      await once(socket, "secureConnect");
      assert.equal(createHash("sha256").update(socket.getPeerCertificate().raw).digest("hex"), pin);
      const pairing = op === "pair" ? { name: "Isolated fixture", token } : {};
      socket.write(JSON.stringify({ v: 1, op, key, ...pairing, ...args }) + "\n");
      let data = "";
      for await (const chunk of socket) data += chunk;
      return JSON.parse(data);
    } finally { socket.destroy(); }
  };
}

function claude(project, id, url, tool, prompt) {
  const env = process.env;
  const script = [
    "import subprocess,sys",
    "s=subprocess.STARTUPINFO()",
    "s.dwFlags|=subprocess.STARTF_USESHOWWINDOW",
    "s.wShowWindow=0",
    "p=subprocess.Popen(sys.argv[1:],startupinfo=s,creationflags=subprocess.CREATE_NEW_CONSOLE)",
    "try:",
    " print(p.pid,flush=True)",
    " sys.stdin.readline()",
    "finally:",
    " p.kill()",
    " p.wait()",
  ].join("\n");
  return spawn(env.CLAWD_TEST_PYTHON, ["-I", "-c", script, env.CLAWD_TEST_CLAUDE, "--session-id", id,
    "--debug-file", path.join(env.HOME, "test-claude.log"),
    "--tools", tool, "--strict-mcp-config", "--setting-sources", "user", prompt], {
    windowsHide: true, cwd: project,
    env: { HOME: env.HOME, USERPROFILE: env.HOME, APPDATA: env.HOME, LOCALAPPDATA: env.HOME,
      TEMP: env.HOME, TMP: env.HOME, CLAUDE_CONFIG_DIR: env.CLAUDE_CONFIG_DIR, SystemRoot: env.SystemRoot,
      PATH: env.CLAWD_TEST_HOOK_PATH, PATHEXT: ".COM;.EXE;.BAT;.CMD", WINDIR: env.SystemRoot,
      COMSPEC: path.join(env.SystemRoot, "System32/cmd.exe"),
      ANTHROPIC_BASE_URL: url, ANTHROPIC_API_KEY: "fake-only",
      HTTP_PROXY: "http://127.0.0.1:1", HTTPS_PROXY: "http://127.0.0.1:1", NO_PROXY: "127.0.0.1",
      DISABLE_AUTOUPDATER: "1", CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: "1" },
  });
}

module.exports = async function verify({ click, read, profile, root, state, waitFor, mode, external, context }) {
  const file = name => path.join(profile, name);
  const question = mode === "question";
  const tool = question ? "AskUserQuestion" : "Read";
  const prompt = question ? "Ask which sample to use." : "Read the synthetic file.";
  const rowsKey = question ? "questionRows" : "approvalRows";
  const config = file(".claude");
  assert.equal(config, process.env.CLAUDE_CONFIG_DIR);
  const server = require(path.join(root, "hooks/server-config"));
  await waitFor("local application hooks", () => {
    const identity = server.readRuntimeIdentity();
    if (!identity.ok || identity.ownerPid !== process.pid) return false;
    const settings = JSON.parse(fs.readFileSync(file(".claude/settings.json")));
    const target = settings.hooks?.PermissionRequest?.[0]?.hooks?.[0];
    return target?.type === "http" && target.url === server.buildPermissionUrl(identity.port) &&
      settings.hooks.SessionStart?.[0].hooks[0].command.includes(root.replaceAll("\\", "/")) &&
      settings.permissions?.ask?.[0] === "Read";
  });
  console.log("Verified active desktop owns the isolated Claude hooks");
  const invite = (await read()).lan.invite;
  fs.writeFileSync(file("pair.gif"), Buffer.from(invite.qr.split(",")[1], "base64"), { flag: "wx" });
  fs.writeFileSync(file("pin"), state.lan.pin, { flag: "wx" });
  const request = external ? undefined : testPhone(file("pair.gif"), state.lan.pin);
  if (request) assert.equal((await request("pair")).ok, true);
  const paired = async () => (await read()).lan.devices[0];
  const phone = await waitFor("pairing", paired);
  if (external) {
    await waitFor("phone confirmation", () => fs.existsSync(file("confirm")));
    assert.equal(phone.code, fs.readFileSync(file("confirm"), "utf8").trim());
  }
  const press = selector => click('[data-settings-focus-key="lan-' + selector + '"]');
  await press("grant-" + phone.id);
  await waitFor("grant", async () => (await paired()).allowed);
  await press("activity-" + phone.id);
  await waitFor("activity", async () => (await paired()).activity);
  await press(question ? "questions-enabled" : "approvals-enabled");
  await waitFor("authorization", async () => (await read())[question ? "questionsEnabled" : "approvalsEnabled"]);
  if (external) {
    fs.writeFileSync(file("enabled"), "yes");
    await waitFor("anonymous background registration", async () => {
      const peer = await paired();
      return peer.claudeAlerts && !peer.online;
    });
  } else assert.equal((await request("sync")).ok, true);
  console.log("Paired, granted and enabled", tool);
  const project = file("workspace");
  fs.mkdirSync(project);
  const id = randomUUID();
  const marker = "ISOLATED_" + randomBytes(16).toString("hex");
  const sample = path.join(project, "sample.txt");
  fs.writeFileSync(sample, marker, { flag: "wx" });
  fs.writeFileSync(path.join(config, ".claude.json"), JSON.stringify({
    hasCompletedOnboarding: true, theme: "dark", customApiKeyResponses: { approved: ["fake-only"] },
    projects: { [project.replaceAll("\\", "/")]: { hasTrustDialogAccepted: true } },
  }));
  let calls = 0, results = 0, reviewed = 0, permitted = false;
  const model = require("node:http").createServer(async (req, res) => {
    if (!req.url.startsWith("/v1/messages")) return res.writeHead(404).end();
    const chunks = [];
    for await (const chunk of req) chunks.push(chunk);
    const raw = Buffer.concat(chunks).toString("utf8");
    const body = JSON.parse(raw);
    if (!raw.includes(prompt) || !body.tools?.some(item => item.name === tool) ||
        body.stream !== true) return reply(res, body, false, sample, 0);
    calls++;
    const matches = body.messages.flatMap(message => message.content).filter(block =>
      block?.type === "tool_result" && block.tool_use_id === (question ? "toolu_isolated_question" : "toolu_isolated_read"));
    for (const result of matches) {
      results++;
      permitted = JSON.stringify(result.content).includes(question ? "Bravo" : marker);
    }
    if (calls === 1) await delay(2500);
    reply(res, body, calls === 1, sample, calls, question);
  });
  model.listen(0, "127.0.0.1");
  await once(model, "listening");
  const oldReview = dialog.showMessageBox;
  const requests = [];
  require("node:diagnostics_channel").channel("http.server.request.start").subscribe(({ request }) => {
    if (request.method === "POST" && /^\/(state|permission)/.test(request.url)) requests.push(request.url.split("/")[1]);
  });
  const child = claude(project, id, "http://127.0.0.1:" + model.address().port, tool, prompt);
  const closed = once(child, "close");
  child.stderr.resume();
  try {
    const pid = Number((await Promise.race([once(child.stdout, "data"), closed]))[0]);
    assert.ok(pid > 0 && child.exitCode === null);
    const limit = Date.now() + 15000;
    let item;
    let lastState;
    while (Date.now() < limit) {
      if (request) await request("sync");
      const snapshot = await read();
      const matched = context.readSessions().sessions.find(row => row.rawSessionId === id);
      const runtime = matched && context.readRuntime(matched.id);
      const pending = context.pending().find(row => row.rawSessionId === id);
      const trace = JSON.stringify({ calls, requests, matched: !!matched, samePid: runtime?.agentPid === pid,
        live: runtime?.pidReachable, headless: runtime?.headless, tool: pending?.toolName,
        pending: context.pending().length, sameSession: !!pending && pending.sessionId === matched?.id,
        enabled: snapshot.approvalsEnabled, target: !!runtime && runtime.rawSessionId === id,
        detail: pending && !!require("../host/read-approval").explainRead(pending, runtime),
        profile: pending?.profileId, isLocal: pending?.agentId === "claude-code", liveEntry: pending && context.isPermissionEntryLive(pending),
        remote: pending?.remoteOnly, requestsCount: pending?.remoteApprovalRequests?.length,
        headers: pending?.res?.headersSent, abort: pending?.remoteApprovalAbortController?.signal?.aborted,
        registered: require(path.join(root, "src/companion/main.js")).approvalClients().length });
      if (trace !== lastState) console.log(trace);
      lastState = trace;
      if (snapshot[rowsKey]?.length) {
        assert.equal(snapshot[rowsKey].length, 1);
        item = snapshot[rowsKey][0];
        break;
      }
      await delay(600);
    }
    if (!item) {
      console.error("No mobile card", { calls, results, targets: (await read()).targets?.length });
      throw Error("Expected a live desktop " + tool + " request");
    }
    assert.equal(item.question, question ? "Which sample?" : "sample.txt");
    dialog.showMessageBox = async (_win, options) => {
      assert.equal(options.defaultId, 0);
      assert.equal(options.cancelId, 0);
      assert.ok(options.detail.includes(phone.code) && options.detail.includes(question ? "Which sample?" : "Read · sample.txt"));
      reviewed++;
      return { response: 1 };
    };
    await press((question ? "question-" : "approval-") + phone.id + "-" + item.id);
    await waitFor("share", async () => reviewed === 1 && !(await read())[rowsKey].length);
    console.log("Full desktop confirmed the intended phone and", tool);
    fs.writeFileSync(file("shared"), "yes");
    assert.equal(results, 0);
    if (request) {
      const list = await request(question ? "questions" : "readApprovals");
      assert.equal(list.items?.length, 1);
      if (question) assert.equal(list.items[0].options[1].label, "Bravo");
      else assert.equal(list.items[0].path, "sample.txt");
      const answer = { requestId: list.items[0].id, choice: mode === "allow" ? 0 : 1 };
      const operation = question ? "answerQuestion" : "answerReadApproval";
      assert.equal((await request(operation, answer)).status, "accepted");
      assert.equal((await request(operation, answer)).ok, false);
    }
    await waitFor("original terminal result", () => results > 0);
    await delay(1200);
    process.kill(pid, 0);
    assert.equal(results, 1);
    assert.equal(permitted, mode !== "deny");
    assert.equal(reviewed, 1);
    fs.writeFileSync(file("decision-ok"), mode);
    console.log("Verified one result in original live Claude process");
  } finally {
    dialog.showMessageBox = oldReview;
    child.stdin.end();
    await closed;
    model.close();
    model.closeAllConnections();
  }
  if (request) assert.equal((await request("forget")).ok, true);
  await waitFor("remove test pairing", async () => !(await paired()));
};

module.exports.connectTestPhone = connectTestPhone;
