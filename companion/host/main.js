"use strict";

const { pathToFileURL } = require("node:url");
const path = require("node:path");
const fs = require("node:fs");
const { randomBytes } = require("node:crypto");
const { createRuntime } = require("./host/runtime");

const { interfaces, control, summaries, petState } = require("./host/mobile");
const { profileKey } = require("./host/profile");
const replies = require("./host/replies");
const { createChat } = require("./host/chat");
const { createDelivery } = require("./host/delivery");
const { createMobileQuestions, combinedNotice } = require("./host/mobile-questions");
const { createManagedCodex } = require("./host/codex-managed");
const { previewPlugin } = require("./host/plugin-preview");
const { chooseProjectReference } = require("./host/project-file");
const READ = "companion-plugins:snapshot";
const WRITE = "companion-plugins:set-enabled";
const CHANGE = "companion-plugins:changed";
const settingsURL = pathToFileURL(path.join(__dirname, "..", "settings.html")).href;
let dispose;

async function confirmChat(win, { name, code, row, mode, relay }) {
  const { dialog, app } = require("electron");
  const zh = app.getLocale().startsWith("zh");
  const send = mode === "write";
  const message = relay ? (send ? (zh ? "允许此手机通过中继读取并发送消息？" : "Allow this phone to read and send messages through the relay?")
    : (zh ? "允许此手机通过中继只读此会话？" : "Allow this phone to read this session through the relay?"))
    : zh ? (send ? "允许读取历史、持续查看回复并发送消息？" : "允许读取历史并持续查看回复？")
      : (send ? "Allow history, live replies and sending?" : "Allow history and live replies?");
  const detail = zh ? "只授权这台手机上的这个会话。历史可能包含隐私。无需逐条确认，断开或撤销后结束。"
    : "This phone and session only. History may contain private data. No per-message confirmation until disconnect or revocation.";
  const result = await dialog.showMessageBox(win, {
    type: "warning", buttons: zh ? ["取消", "授权"] : ["Cancel", "Allow"], cancelId: 0, defaultId: 0,
    message, detail: [name + " · " + code, row.project + " · " + row.title, detail].join("\n"),
  });
  return result.response === 1;
}

async function confirmQuestion(win, { device, request }) {
  const { dialog, app } = require("electron");
  const zh = app.getLocale().startsWith("zh");
  const approval = request.kind === "approval";
  const nativeCommand = request.kind === "command";
  const details = nativeCommand ? [request.cwd, request.question] : approval ? ["Read · " + request.detail] : (request.prompts ?? [request]).map(prompt => {
    const labels = request.prompts ? [prompt.options.map(option => option.label).join(" · ")]
      : prompt.options.map(option => option.description ? option.label + " — " + option.description : option.label);
    return [prompt.question, ...(prompt.multiple ? [zh ? "多选" : "Select multiple"] : []),
      ...(prompt.freeText ? [zh ? "可以填写自定义回答。" : "A custom answer is available."] : []), ...labels].join("\n");
  });
  const result = await dialog.showMessageBox(win, {
    type: "warning", cancelId: 0, defaultId: 0,
    buttons: zh ? ["取消", "分享一次"] : ["Cancel", "Share once"],
    message: nativeCommand
      ? (zh ? "让这台手机一次性批准或拒绝该命令？" : "Share this exact command for a one-time decision on this phone?") : approval
      ? (zh ? "让指定手机审批这次文件读取？" : "Share this file-read approval with this phone?")
      : (zh ? "把提问分享给指定手机？" : "Share the questions with this phone?"),
    detail: [device.name + " · " + device.code, (request.agent ?? "Claude Code") + " · " + request.target.slice(0, 8),
      device.relay ? (zh ? "仅本次中继连接" : "Current relay connection only") : (zh ? "仅直连" : "Direct connection only"),
      ...(device.background ? [zh ? "这台手机已开启匿名后台提醒。" : "This phone has enabled anonymous background reminders."] : []),
      ...details].join("\n\n"),
  });
  return result.response === 1;
}

async function chooseDesktopRelay(win, current) {
  const { dialog, app } = require("electron");
  const { readDesktopRelay } = require("./relay/desktop-config");
  const zh = app.getLocale().startsWith("zh");
  const result = await dialog.showOpenDialog(win, {
    title: zh ? "选择电脑中继配置" : "Choose a desktop relay configuration",
    filters: [{ name: "JSON", extensions: ["json"] }], properties: ["openFile"],
  });
  if (result.canceled || result.filePaths.length !== 1 || !current()) return null;
  let endpoint;
  try { endpoint = readDesktopRelay(result.filePaths[0]); }
  catch { throw new Error("Invalid relay configuration"); }
  const review = await dialog.showMessageBox(win, {
    type: "warning", cancelId: 0, defaultId: 0,
    buttons: zh ? ["取消", "仅摘要", "摘要和提醒", "摘要和只读历史", "摘要、提醒和只读历史"]
      : ["Cancel", "Summaries", "Summaries and alerts", "Summaries and read-only history", "Summaries, alerts and read-only history"],
    message: zh ? "通过此中继向获准手机提供哪些信息？" : "What may paired, authorized phones read through this relay?",
    detail: endpoint.hostname + ":" + endpoint.port + "\nSHA-256 · " + endpoint.fingerprint,
    checkboxLabel: zh ? "允许另行授予会话中继发送权限（需选择历史）"
      : "Allow separate relay sending grants for sessions (requires history)", checkboxChecked: false,
  });
  if (![1, 2, 3, 4].includes(review.response) || !current()) return null;
  const decisions = await dialog.showMessageBox(win, {
    type: "warning", cancelId: 0, defaultId: 0,
    buttons: zh ? ["不开启", "允许逐次分享"] : ["Keep off", "Allow individual shares"],
    message: zh ? "允许本次中继分享受管 Codex 提问和命令审批？" : "Allow managed Codex questions and command approvals on this relay?",
    detail: zh ? "每次分享都要确认手机和内容。已获准提醒的手机可收到匿名提示。"
      : "Confirm the phone and content for each share. Phones authorized for reminders can receive anonymous alerts.",
  });
  return current()
    ? { ...endpoint, backgroundNotices: [2, 4].includes(review.response), readHistory: review.response >= 3,
      ...(decisions.response === 1 ? { managedDecisions: true } : {}),
      ...(review.response >= 3 && review.checkboxChecked === true ? { writeChat: true } : {}) } : null;
}

async function choosePhoneRelay(win, device, pin, current) {
  const { app, dialog } = require("electron");
  const { readPhoneRelay } = require("./relay/desktop-config");
  const zh = app.getLocale().startsWith("zh");
  const choice = await dialog.showOpenDialog(win, {
    title: zh ? "选择手机中继配置 android.json" : "Choose the phone configuration android.json",
    filters: [{ name: "JSON", extensions: ["json"] }], properties: ["openFile"],
  });
  if (choice.canceled || choice.filePaths.length !== 1 || !current()) return null;
  let profile;
  try { profile = readPhoneRelay(choice.filePaths[0]); }
  catch { throw Error("Invalid phone configuration"); }
  if (profile.desktopPin !== pin) throw Error("Computer identity mismatch");
  const answer = await dialog.showMessageBox(win, {
    type: "warning", cancelId: 0, defaultId: 0,
    buttons: zh ? ["取消", "允许领取一次"] : ["Cancel", "Allow one pickup"],
    message: zh ? "将中继配置分享给此手机？" : "Share the relay configuration with this phone?",
    detail: [device.name + " · " + device.code, profile.host + ":" + profile.port, "SHA-256 · " + profile.fingerprint,
      zh ? "领取期限为两分钟。手机可保存配置。领取后需在中继服务器撤销路由才能使此配置失效。"
        : "Available for two minutes. The phone can save this configuration. Revoke the route on the server to invalidate it after pickup."].join("\n"),
  });
  return answer.response === 1 && current() ? profile : null;
}

async function chooseManagedCodex(win, current) {
  const { dialog, app } = require("electron");
  const zh = app.getLocale().startsWith("zh");
  async function choose(title, property, valid) {
    const result = await dialog.showOpenDialog(win, { title, properties: [property] });
    if (!current() || result.canceled || result.filePaths.length !== 1) return null;
    const value = fs.realpathSync.native(result.filePaths[0]);
    if (!valid(value)) throw Error("Invalid managed Codex selection");
    return value;
  }
  const executable = await choose(zh ? "选择本机 Codex 程序" : "Choose the local Codex executable", "openFile",
    value => /^codex(?:\.exe)?$/i.test(path.basename(value)) && fs.statSync(value).isFile());
  if (!executable) return null;
  const directory = value => fs.statSync(value).isDirectory();
  const cwd = await choose(zh ? "选择 Codex 计划项目" : "Choose the Codex planning project", "openDirectory", directory);
  if (!cwd) return null;
  const home = await choose(zh ? "选择已配置的 Codex 配置目录" : "Choose a configured Codex profile directory", "openDirectory", directory);
  if (!home) return null;
  const confirmation = await dialog.showMessageBox(win, { type: "question", cancelId: 0, defaultId: 0,
    buttons: zh ? ["取消", "开启只读计划", "开启计划并逐次审批命令"]
      : ["Cancel", "Start read-only planning", "Start planning with one-time command approvals"],
    message: zh ? "在所选项目中开启新的 Codex 计划？" : "Start a new Codex plan in the selected project?",
    detail: [executable, cwd, home].join("\n"),
  });
  return [1, 2].includes(confirmation.response) && current()
    ? { executable, cwd, home, allowCommands: confirmation.response === 2 } : null;
}

function attach({ ipcMain, getSettingsWindow, profile, secureStorage, readSessions, readRuntime, pending,
  isPermissionEntryLive, processIdentity, chatOptions, confirmReply = replies.ask, reviewQuestion = confirmQuestion,
  chooseRelay = chooseDesktopRelay, choosePhoneProfile = choosePhoneRelay, chooseCodex = chooseManagedCodex }, factory = createRuntime) {
  let revision = 0;
  let closed = false;
  const installed = [];
  function target() {
    const win = getSettingsWindow();
    if (!win || win.isDestroyed()) return null;
    const wc = win.webContents;
    return wc && !wc.isDestroyed() && wc.mainFrame?.url === settingsURL ? wc : null;
  }
  let reviewing = false;
  let choices = [];
  let targets = [];
  // A plugin snapshot can already be in flight when the desktop revokes access.
  // Only a new desktop grant/start may reopen the corresponding boundary.
  const recipients = new Map();
  const blocked = new Set();
  const activityBlocked = new Set();
  const reopening = new Set();
  let stopped = false;
  let relayGeneration = Symbol();
  let choosingRelay = false;
  let choosingProfile = false;
  let questions;
  let approvals;
  let managed;
  const managedBackground = new Map();
  const claudeBackground = new Map();
  const relayBackground = new Map();
  const relayRecipients = new Map();
  let decisionRoute = null;
  let choosingCodex = false;
  let codexGeneration = Symbol();
  let questionError = false;
  let approvalError = false;
  function activeRelay(lan) {
    return Boolean(decisionRoute && lan?.running && lan.relayActive && decisionRoute === lan.decisionRoute);
  }
  function decisionRecipient(id, expected, relay = false) {
    const lan = runtime.snapshot().lan;
    const device = lan?.running && lan.devices.find(row => row.id === id);
    if (closed || !device || !canShare(device)) return null;
    if (relay && !activeRelay(lan)) return null;
    const background = (relay ? relayBackground : managedBackground).get(id);
    if (device.activity && !activityBlocked.has(id) && (!relay || lan.relayNotices) && background &&
        performance.now() < background.until && (expected === undefined || expected === background.lease)) {
      return { name: device.name, code: device.code, lease: background.lease, background: true, relay };
    }
    const lease = (relay ? relayRecipients : recipients).get(id);
    const online = relay ? device.relayOnline && device.relayInteractive && device.relayLease === lease : device.online;
    return online && lease && (expected === undefined || expected === lease)
      ? { name: device.name, code: device.code, lease, relay } : null;
  }
  function publishManaged() {
    revision++;
    try { target()?.send(CHANGE, view(runtime.snapshot())); } catch { /* Settings may have closed. */ }
  }
  function dropBackground(id, records = managedBackground) {
    const entry = records.get(id);
    if (!entry) return;
    clearTimeout(entry.timer);
    records.delete(id);
    if (records === claudeBackground) {
      questions?.revoke(id, entry.lease);
      approvals?.revoke(id, entry.lease);
    } else managed?.revoke(id, entry.lease);
  }
  function claudeRecipient(id) {
    const entry = claudeBackground.get(id);
    if (!entry || closed || performance.now() >= entry.until) return null;
    const lan = runtime.snapshot().lan;
    const device = lan?.running && lan.devices.find(d => d.id === id);
    return device && device.activity && !activityBlocked.has(id) && canShare(device)
      ? { name: device.name, code: device.code, lease: entry.lease, background: true } : null;
  }
  function clearRelayDecisions() {
    decisionRoute = null;
    for (const id of relayBackground.keys()) dropBackground(id, relayBackground);
    for (const [id, lease] of relayRecipients) managed?.revoke(id, lease);
    relayRecipients.clear();
  }
  function decisionNotice(id, relay = false, claude = false) {
    const lan = runtime.snapshot().lan;
    const device = lan?.running && lan.devices.find(row => row.id === id);
    if (!device || !canShare(device) || !device.activity || activityBlocked.has(id)) return { ok: false, error: "denied" };
    if (relay && (!activeRelay(lan) || !lan.relayNotices)) return { ok: false, error: "denied" };
    const records = claude ? claudeBackground : relay ? relayBackground : managedBackground;
    let entry = records.get(id);
    if (entry && performance.now() >= entry.until) { dropBackground(id, records); entry = null; }
    const appeared = !entry;
    entry ??= { lease: Symbol() };
    clearTimeout(entry.timer);
    entry.until = performance.now() + 50_000;
    entry.timer = setTimeout(() => { dropBackground(id, records); publishManaged(); }, 50_000).unref();
    records.set(id, entry);
    if (appeared) publishManaged();
    return { ok: true, pending: claude
      ? combinedNotice(entry, questions?.notice(id, entry.lease), approvals?.notice(id, entry.lease))
      : managed?.notice(id, entry.lease) ?? null };
  }
  function freeze(id) {
    if (id === undefined) {
      stopped = true;
      relayGeneration = Symbol();
      clearRelayDecisions();
      for (const id of managedBackground.keys()) dropBackground(id);
      for (const id of claudeBackground.keys()) dropBackground(id, claudeBackground);
      recipients.clear();
      reopening.clear();
      questions?.enable(false);
      approvals?.enable(false);
      codexGeneration = Symbol();
      managed?.stop();
    } else {
      blocked.add(id);
      dropBackground(id, claudeBackground);
      dropBackground(id);
      dropBackground(id, relayBackground);
      relayRecipients.delete(id);
      reopening.delete(id);
      recipients.delete(id);
      questions?.revoke(id);
      approvals?.revoke(id);
      managed?.revoke(id);
    }
    chat?.invalidate(id);
  }
  function reconcileRecipients(lan, failed) {
    const online = new Set();
    if (!stopped && lan?.running) {
      for (const d of lan.devices) {
        if (!d.activity) {
          questions?.revokeReminder(d.id);
          approvals?.revokeReminder(d.id);
        }
        // An old snapshot carrying pre-revocation chat modes is not a fresh grant.
        if (!failed && d.allowed && reopening.has(d.id) && !Object.keys(d.chats ?? {}).length) {
          reopening.delete(d.id);
          blocked.delete(d.id);
        }
        if (d.allowed && d.online && !blocked.has(d.id)) online.add(d.id);
      }
    }
    for (const [id, lease] of recipients) if (!online.has(id)) {
      recipients.delete(id);
      questions?.revoke(id, lease);
      approvals?.revoke(id, lease);
      managed?.revoke(id, lease);
    }
    for (const id of online) if (!recipients.has(id)) recipients.set(id, Symbol());
    for (const id of managedBackground.keys()) {
      const device = lan?.running && lan.devices.find(d => d.id === id);
      if (!device || !canShare(device) || !device.activity) dropBackground(id);
    }
    for (const id of claudeBackground.keys()) {
      if (!claudeRecipient(id)) dropBackground(id, claudeBackground);
    }
    const visits = new Map();
    if (activeRelay(lan)) for (const d of lan.devices) {
      if (canShare(d) && d.relayOnline && d.relayInteractive && d.relayLease) visits.set(d.id, d.relayLease);
    }
    for (const [id, lease] of relayRecipients) if (visits.get(id) !== lease) {
      managed?.revoke(id, lease);
      relayRecipients.delete(id);
    }
    for (const [id, lease] of visits) relayRecipients.set(id, lease);
    for (const [id, entry] of relayBackground) {
      const device = activeRelay(lan) && lan.relayNotices && lan.devices.find(d => d.id === id);
      if (!device || !canShare(device) || !device.activity || (entry.claim && entry.claim !== visits.get(id))) {
        dropBackground(id, relayBackground);
      }
    }
  }
  function view({ enabled, status, error, version, lan, failed, chatError }) {
    let visibleLan = lan;
    if (lan?.devices && (lan.decisionRoute || claudeBackground.size || lan.devices.some(d => d.profileLease || Object.hasOwn(d, "relayLease") || managedBackground.has(d.id)))) {
      const { decisionRoute: hidden, ...publicLan } = lan;
      visibleLan = { ...publicLan, ...(activeRelay(lan) ? { relayDecisions: true } : {}),
        devices: lan.devices.map(({ relayLease, profileLease, ...device }) => {
          const relay = decisionRecipient(device.id, undefined, true);
          return { ...device, ...(decisionRecipient(device.id)?.background ? { decisionAlerts: true } : {}),
            ...(claudeRecipient(device.id) ? { claudeAlerts: true } : {}),
            ...(relay ? { relayDecision: true, relayDecisionAlerts: Boolean(relay.background) } : {}) };
        }) };
    }
    return { enabled, status, error, version, revision, lan: visibleLan, failed, chatError, choices, targets,
      questionsAvailable: Boolean(questions), questionsEnabled: questions?.enabled() === true,
      questionRows: questions?.local() ?? [], questionError,
      managedCodex: managed?.snapshot(),
      approvalsEnabled: approvals?.enabled() === true, approvalRows: approvals?.local() ?? [], approvalError,
      hosts: status === "running" ? interfaces() : [] };
  }
  let polling;
  let sharingActivity = false;
  const canShare = d => !stopped && d.allowed && !blocked.has(d.id);
  function updateSessions() {
    let rows = [];
    choices = [];
    targets = [];
    try {
      const lan = runtime.snapshot().lan;
      if (!lan?.running || !lan.devices.some(canShare)) return;
      const allowActivity = lan.devices.some(d => canShare(d) && d.activity);
      const snapshot = readSessions?.();
      rows = summaries(snapshot, allowActivity, allowActivity ? pending?.() : undefined);
      choices = replies.choices(snapshot);
      targets = chat ? chat.listed(snapshot) : [];
    } catch { /* clear stale summaries */ }
    try { runtime.android({ op: "sessions", rows }); } catch { /* child shutting down */ }
  }
  const chat = readRuntime && pending && createChat({
    profile, readSessions, readRuntime, pending, getLan: () => runtime.snapshot().lan,
    dispatch: command => runtime.android(command),
    delivery: chatOptions?.delivery || createDelivery(),
    history: chatOptions?.history,
    confirm: chatOptions?.confirm || (item => confirmChat(getSettingsWindow(), item)),
  });
  if ([pending, isPermissionEntryLive, readSessions, readRuntime].every(fn => typeof fn === "function")) {
    const context = { pending, isPermissionEntryLive, readSessions, readRuntime, processIdentity,
      reminder: claudeRecipient,
      recipient(id) {
        const lease = recipients.get(id);
        const lan = runtime.snapshot().lan;
        const device = lan?.running && lan.devices.find(d => d.id === id);
        return !closed && lease && device?.online && canShare(device)
          ? { lease, name: device.name, code: device.code, activity: device.activity && !activityBlocked.has(id) } : null;
      },
      onChange() {
        queueMicrotask(() => {
          if (closed) return;
          revision++;
          try { target()?.send(CHANGE, view(runtime.snapshot())); } catch { /* settings may have closed */ }
        });
      },
    };
    questions = createMobileQuestions(context);
    approvals = createMobileQuestions({ ...context, approval: true });
    managed = createManagedCodex({ recipient: decisionRecipient, onChange: context.onChange });
  }
  function onRequest(request) {
    const denied = { ok: false, error: "denied" };
    if (closed) return denied;
    if (request && (Object.hasOwn(request, "decisionRoute") || Object.hasOwn(request, "decisionEpoch"))) {
      const { decisionRoute: route, decisionEpoch, ...input } = request;
      const { op, deviceId } = input;
      if (!route || route !== decisionRoute || !activeRelay(runtime.snapshot().lan)) return denied;
      if (op === "decisionNoticeState") {
        return Object.keys(request).length === 3 ? decisionNotice(deviceId, true) : denied;
      }
      if (!decisionEpoch || relayRecipients.get(deviceId) !== decisionEpoch ||
          !decisionRecipient(deviceId, decisionEpoch, true)) return denied;
      const command = op === "commandApprovals" || op === "answerCommandApproval";
      if (!command && (!questions?.enabled() ||
          !["questionForms", "answerQuestion", "answerQuestionText", "answerQuestionForm"].includes(op))) return denied;
      const item = managed?.request(input, true);
      if (op.startsWith("answer")) return item ?? denied;
      // Once opened, a background share may only be decided in that foreground visit.
      const entry = relayBackground.get(deviceId);
      if (item && entry && managed.notice(deviceId, entry.lease)) entry.claim = decisionEpoch;
      return { ok: true, items: item ? [item] : [] };
    }
    if (request?.op === "decisionNoticeState") return Object.keys(request).length === 2 ? decisionNotice(request.deviceId) : denied;
    if (request?.op === "claudeNoticeState") return Object.keys(request).length === 2
      ? decisionNotice(request.deviceId, false, true) : denied;
    if (request?.op === "commandApprovals") {
      const item = managed?.request(request);
      return { ok: true, items: item ? [item] : [] };
    }
    if (request?.op === "answerCommandApproval") return managed?.request(request) ?? denied;
    if (["questions", "questionsV2", "questionForms", "answerQuestion", "answerMultiQuestion", "answerQuestionText",
      "answerQuestionForm"].includes(request?.op)) {
      const codex = questions?.enabled() ? managed?.request(request) : null;
      if (request.op.startsWith("answer") && codex) return codex;
      const local = questions?.request(request) ?? denied;
      return codex && local.ok ? { ...local, items: [codex, ...local.items].slice(0, 32) } : local;
    }
    if (["readApprovals", "answerReadApproval"].includes(request?.op)) return approvals?.request(request) ?? denied;
    if (!["pet", "noticeState"].includes(request?.op)) return chat?.request(request) || denied;
    // Background state polling is authorized separately from chat presence.
    const lan = runtime.snapshot().lan;
    const device = lan?.running && lan.devices.find(d => d.id === request.deviceId);
    if (!device || !canShare(device) || !device.activity || activityBlocked.has(device.id)) return denied;
    try {
      if (request.op === "noticeState") {
        if (Object.keys(request).length !== 2) return denied;
        const snapshot = readSessions?.();
        if (!Array.isArray(snapshot?.sessions)) return { ok: false, error: "unavailable" };
        const items = summaries(snapshot, true, pending?.()).filter(row => row.activity)
          .map(({ id, activity }) => ({ id, activity }));
        const currentLan = runtime.snapshot().lan;
        const current = currentLan?.running && currentLan.devices.find(d => d.id === request.deviceId);
        if (closed || !current || !canShare(current) || !current.activity || activityBlocked.has(current.id)) return denied;
        return { ok: true, items };
      }
      return { ok: true, state: petState(readSessions?.(), pending?.(), readRuntime) };
    } catch {
      if (request.op === "noticeState") return { ok: false, error: "unavailable" };
      return { ok: true, state: "idle" };
    }
  }
  const runtime = factory({ profile, onRequest,
    onChange(snapshot) {
    if (closed) return;
    if (!snapshot.lan?.running) managed?.stop();
    reconcileRecipients(snapshot.lan, snapshot.failed);
    const allowed = snapshot.lan?.running && snapshot.lan.devices.some(canShare);
    if (!allowed) { choices = []; targets = []; }
    chat?.reconcile(snapshot.lan);
    const activity = !!allowed && snapshot.lan.devices.some(d => canShare(d) && d.activity);
    if (allowed && (!polling || activity !== sharingActivity)) updateSessions();
    sharingActivity = activity;
    if (allowed && !polling) {
      polling = setInterval(updateSessions, 3000);
    } else if (!allowed && polling) {
      clearInterval(polling);
      polling = null;
      if (snapshot.lan) runtime.android({ op: "sessions", rows: [] });
    }
    revision++;
    // Closing the window between a process event and delivery is harmless.
    try { target()?.send(CHANGE, view(snapshot)); } catch { /* reload reads current state */ }
  } });
  function close() {
    if (closed) return;
    closed = true;
    freeze();
    clearInterval(polling);
    for (const channel of installed) ipcMain.removeHandler(channel);
    runtime.stop();
  }
  close.approvalClients = () => !closed && !stopped && (recipients.size || [...claudeBackground.keys()].some(claudeRecipient))
    ? [...(questions?.clients() ?? []), ...(approvals?.clients() ?? [])] : [];
  close.suspendDecisions = () => {
    questions?.reset();
    approvals?.reset();
    managed?.revoke();
  };
  function handle(channel, action) {
    ipcMain.handle(channel, (event, ...args) => {
      const wc = target();
      if (closed || !wc || wc !== event.sender || event.senderFrame !== wc.mainFrame) {
        throw new Error("Invalid settings sender");
      }
      const result = action(args);
      return result instanceof Promise ? result.then(view) : view(result);
    });
    installed.push(channel);
  }
  try {
    handle(READ, args => {
      if (args.length) throw new Error("Unexpected arguments");
      return runtime.snapshot();
    });
    let previewingManifest = false;
    let choosingProjectFile = false;
    handle("companion-plugins:preview-manifest", async args => {
      if (args.length || previewingManifest) throw Error("Manifest preview unavailable");
      const owner = target();
      const frame = owner.mainFrame;
      const current = () => !closed && target() === owner && owner.mainFrame === frame;
      previewingManifest = true;
      try { await previewPlugin(getSettingsWindow(), current); }
      finally { previewingManifest = false; }
      return runtime.snapshot();
    });
    handle("companion-plugins:android", args => {
      if (args.length !== 1) throw Error("Expected one Android action");
      const command = control(args[0]);
      if (command.op === "stop") freeze();
      if (command.op === "relayStart") {
        if (choosingRelay || stopped || !runtime.snapshot().lan?.running) throw Error("Relay unavailable");
        choosingRelay = true;
        const owner = target();
        const frame = owner.mainFrame;
        const generation = relayGeneration;
        const current = () => !closed && target() === owner && owner.mainFrame === frame && generation === relayGeneration &&
          !stopped && runtime.snapshot().lan?.running === true;
        return Promise.resolve().then(() => current() ? chooseRelay(getSettingsWindow(), current) : null)
          .then(endpoint => {
            if (endpoint && current()) {
              relayGeneration = Symbol();
              chat?.invalidateRelay();
              clearRelayDecisions();
              if (endpoint.managedDecisions === true) decisionRoute = randomBytes(16).toString("hex");
              runtime.android({ op: "relayStart", endpoint, ...(decisionRoute ? { decisionRoute } : {}) });
            }
            return runtime.snapshot();
          }).finally(() => { choosingRelay = false; });
      }
      if (command.op === "shareRelayProfile") {
        const owner = target();
        const frame = owner.mainFrame;
        const generation = relayGeneration;
        const find = () => {
          const lan = runtime.snapshot().lan;
          return !closed && !stopped && generation === relayGeneration && lan?.running && lan.relayActive &&
            target() === owner && owner.mainFrame === frame && !lan.devices.some(d => d.profilePending) &&
            lan.devices.find(d => d.online && d.id === command.id && d.profileLease);
        };
        const device = find();
        if (!device || choosingProfile || choosingRelay) throw Error("Relay share unavailable");
        const lease = device.profileLease;
        const current = () => find()?.profileLease === lease;
        const pin = runtime.snapshot().lan.pin;
        choosingProfile = true;
        return Promise.resolve().then(() => current() ? choosePhoneProfile(getSettingsWindow(), device, pin, current) : null)
          .then(profile => {
            if (profile && current()) runtime.android({ op: command.op, id: device.id, lease, profile });
            return runtime.snapshot();
          }).finally(() => { choosingProfile = false; });
      }
      if (command.op === "relayStop") {
        relayGeneration = Symbol();
        clearRelayDecisions();
        chat?.invalidateRelay();
      }
      if (command.op === "managedCodexStart") {
        if (!managed || choosingCodex || stopped || !runtime.snapshot().lan?.running ||
            !["stopped", "failed"].includes(managed.snapshot().state)) throw Error("Codex unavailable");
        choosingCodex = true;
        const owner = target();
        const frame = owner.mainFrame;
        const generation = codexGeneration;
        const active = () => !closed && generation === codexGeneration && target() === owner && owner.mainFrame === frame &&
          !stopped && runtime.snapshot().lan?.running === true;
        return Promise.resolve().then(() => active() ? chooseCodex(getSettingsWindow(), active) : null)
          .then(selection => selection && active() ? managed.start(selection) : false)
          .then(() => runtime.snapshot()).finally(() => { choosingCodex = false; });
      }
      if (command.op === "managedCodexStop") {
        codexGeneration = Symbol();
        managed?.stop();
        return runtime.snapshot();
      }
      if (command.op === "managedCodexPrompt") {
        if (!managed || stopped) throw Error("Codex unavailable");
        return managed.prompt(command.prompt).then(() => runtime.snapshot());
      }
      if (["managedCodexAnswer", "managedCodexFormAnswer"].includes(command.op)) {
        if (!stopped) managed?.answer(command.requestId, command.choices ?? command.choice);
        return runtime.snapshot();
      }
      if (command.op === "questionsEnabled" || command.op === "approvalsEnabled") {
        const approval = command.op === "approvalsEnabled";
        const inbox = approval ? approvals : questions;
        if (!inbox || (command.allowed && !runtime.snapshot().lan?.running)) throw Error("Unavailable");
        inbox.enable(command.allowed);
        if (!approval && !command.allowed) managed?.revoke();
        if (approval) approvalError = false; else questionError = false;
        return runtime.snapshot();
      }
      if (command.op === "activity" && !command.allowed) {
        activityBlocked.add(command.id);
        questions?.revokeReminder(command.id);
        approvals?.revokeReminder(command.id);
        dropBackground(command.id, claudeBackground);
        dropBackground(command.id);
        dropBackground(command.id, relayBackground);
      }
      if (command.op === "revoke" || (command.op === "grant" && !command.allowed)) freeze(command.id);
      const token = recipients.get(command.id);
      const owner = target();
      const frame = owner.mainFrame;
      const sameFrame = () => !closed && target() === owner && owner.mainFrame === frame;
      const current = () => token && recipients.get(command.id) === token && sameFrame();
      if (["shareManagedCommand", "shareRelayCommand", "shareRelayQuestion"].includes(command.op)) {
        const relay = command.op !== "shareManagedCommand";
        const question = command.op === "shareRelayQuestion";
        if (!managed || (question && !questions?.enabled()) || !decisionRecipient(command.id, undefined, relay)) throw Error("Unavailable");
        return managed.share(command.requestId, command.id, item => reviewQuestion(getSettingsWindow(), item),
          () => sameFrame() && (!question || questions.enabled()), question ? "question" : "command", relay)
          .catch(() => false).then(shared => {
            if (question) questionError = !shared; else approvalError = !shared;
            return runtime.snapshot();
          });
      }
      if (command.op === "shareQuestion" || command.op === "shareApproval") {
        const approval = command.op === "shareApproval";
        if (!approval && !questions?.enabled()) throw Error("Unavailable");
        const native = !approval && managed?.owns(command.requestId);
        const inbox = approval ? approvals : native ? managed : questions;
        const valid = native ? () => sameFrame() && Boolean(decisionRecipient(command.id))
          : () => current() || (sameFrame() && Boolean(claudeRecipient(command.id)));
        if (!inbox || !valid()) throw Error("Unavailable");
        return inbox.share(command.requestId, command.id, item => reviewQuestion(getSettingsWindow(), item), valid)
          .catch(() => false)
          .then(shared => {
            if (approval) approvalError = !shared; else questionError = !shared;
            return runtime.snapshot();
          });
      }
      if (command.op === "chat") {
        if (!chat || (command.mode !== null && !current())) throw Error("Unavailable");
        return chat.authorize(command, current)
          .then(() => runtime.snapshot())
          .catch(() => ({ ...runtime.snapshot(), chatError: true }));
      }
      if (command.op === "projectFile") {
        if (choosingProjectFile || !current()) throw Error("Project file unavailable");
        const scope = chat?.projectScope(command.id, command.sessionId);
        if (!scope) throw Error("Project unavailable");
        choosingProjectFile = true;
        return chooseProjectReference(getSettingsWindow(), scope, () => current() && scope.valid())
          .then(() => runtime.snapshot()).finally(() => { choosingProjectFile = false; });
      }
      if (command.op === "relayHistory") {
        const mode = command.allowed ? (command.mode === "write" ? "write" : "read") : null;
        const findDevice = () => {
          const lan = runtime.snapshot().lan;
          return lan?.relayActive && lan.relayReads && (mode !== "write" || lan.relayWrites)
            ? lan.devices.find(d => d.id === command.id && (mode !== "write" || d.relayInteractive)) : null;
        };
        const lease = findDevice()?.relayLease;
        const generation = relayGeneration;
        const live = () => {
          const device = findDevice();
          return !closed && target() === owner && generation === relayGeneration && lease && device?.relayLease === lease && canShare(device);
        };
        if (!chat || (command.allowed && !live())) throw Error("Unavailable");
        return chat.authorize({ ...command, mode, relay: true }, live)
          .then(() => runtime.snapshot())
          .catch(() => ({ ...runtime.snapshot(), chatError: true }));
      }
      if (command.op === "reviewReply") {
        if (reviewing) throw Error("Confirmation pending");
        reviewing = true;
        return replies.review({
          select() {
            const lan = runtime.snapshot().lan;
            if (!current() || !lan?.running) return null;
            const device = lan.devices.find(d => d.id === command.id);
            return replies.proposal(device, readSessions?.(), command.sessionId);
          },
          confirm: item => confirmReply(getSettingsWindow(), item),
          send: action => runtime.android(action),
        }).then(() => runtime.snapshot()).finally(() => { reviewing = false; });
      }
      if (command.op === "start") {
        if (runtime.snapshot().status !== "running") throw Error("Plugin not running");
        command.profileKey = profileKey(profile, secureStorage);
        relayGeneration = Symbol();
        clearRelayDecisions();
      }
      if (command.op === "grant" && command.allowed && blocked.has(command.id)) reopening.add(command.id);
      if (command.op === "start") stopped = false;
      try {
        const result = runtime.android(command);
        if (command.op === "activity" && command.allowed) activityBlocked.delete(command.id);
        return result;
      }
      catch (error) {
        if (command.op === "start") freeze();
        if (command.op === "grant" && command.allowed) reopening.delete(command.id);
        throw error;
      }
    });
    handle(WRITE, args => {
      if (args.length !== 1 || typeof args[0] !== "boolean") throw new Error("Expected boolean");
      if (!args[0]) freeze();
      return runtime.setEnabled(args[0]);
    });
    return close;
  } catch (error) {
    close();
    throw error;
  }
}

module.exports = {
  attach,
  approvalClients() { return dispose?.approvalClients() ?? []; },
  suspendDecisions() { dispose?.suspendDecisions(); },
  start(context) {
    try { dispose ??= attach({ ...context,
      processIdentity: process.platform === "win32" ? require("./host/claude").approvalProcessIdentity(
        require("../win-process-ancestry").createWindowsProcessQuery()) : undefined,
      secureStorage: require("electron").safeStorage,
      profile: context.profile || path.join(require("electron").app.getPath("userData"), "companion", "android") }); }
    catch { console.warn("Companion plugin host unavailable"); }
  },
  stop() {
    try { dispose?.(); }
    catch { console.warn("Companion plugin host cleanup failed"); }
    dispose = undefined;
  },
};
