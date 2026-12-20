"use strict";

const $ = id => document.getElementById(id);
const manager = document.documentElement.dataset.manager;
const dialog = $("modal");
const sections = { routes: "我的设备", members: "成员", invites: "邀请" };
const sectionButtons = document.querySelectorAll("nav button");
const time = value => new Date(value).toLocaleString("zh-CN", { hour12: false });
const short = id => id.slice(0, 8);
let auth, pending, login, snapshot, expiryTimer, active, outstanding, epoch = 0;
let view = "routes";

function el(tag, text, className) {
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (className) node.className = className;
  return node;
}

function button(label, icon, action, cls) {
  const control = el("button", undefined, cls);
  control.type = "button";
  if (icon) control.append(el("i", undefined, icon));
  control.append(label);
  control.onclick = action;
  return control;
}

function message(text = "") {
  const box = dialog.open ? $("dialogError") : $("status");
  box.hidden = !text;
  box.textContent = text;
}

function download(name, value) {
  const body = typeof value === "string" ? value : JSON.stringify(value, null, 2) + "\n";
  const url = URL.createObjectURL(new Blob([body], { type: "application/octet-stream" }));
  const link = el("a");
  link.href = url;
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function reset() {
  epoch++;
  clearTimeout(expiryTimer);
  active?.abort();
  active = auth = pending = login = snapshot = outstanding = null;
  document.body.removeAttribute("aria-busy");
  if (dialog.open) dialog.close();
  $("content").replaceChildren();
  $("results").replaceChildren();
  for (const id of ["name", "address", "expiry", "fingerprint", "routeCount", "memberCount", "inviteCount", "role", "updated"]) {
    $(id).textContent = "";
  }
  $("server").open = false;
  $("workspace").hidden = $("account").hidden = $("enroll").hidden = $("redeem").hidden = true;
  $("entry").hidden = $("choose").hidden = $("saveLogin").hidden = $("username").disabled = false;
  $("username").value = $("credential").value = "";
  $("pageTitle").textContent = sections.routes;
  view = "routes";
  message();
}

function touch() {
  clearTimeout(expiryTimer);
  if (auth || pending) expiryTimer = setTimeout(() => {
    reset();
    message("已因长时间未操作退出。");
  }, 10 * 60000);
}

function fail(reason) {
  const error = new Error();
  error.display = reason;
  throw error;
}

async function run(operation) {
  if (active) return;
  const start = epoch;
  active = new AbortController();
  message();
  document.body.setAttribute("aria-busy", "true");
  try { await operation(); }
  catch (error) {
    if (start === epoch) message(error.display || "连接中断。请刷新并核对操作结果。");
  } finally {
    if (start === epoch) {
      active = null;
      document.body.removeAttribute("aria-busy");
      touch();
    }
  }
}

async function request(token, input) {
  const start = epoch;
  const response = await fetch("/api", {
    method: "POST", credentials: "omit", cache: "no-store", redirect: "error",
    headers: { "Content-Type": "application/json", "X-Clawd-Manager": manager, Authorization: "Bearer " + token.secret },
    signal: AbortSignal.any([active.signal, AbortSignal.timeout(10000)]),
    body: JSON.stringify(input),
  });
  const result = await response.json();
  if (start !== epoch) throw Error();
  if (response.status === 403) {
    if (input.op === "list") { reset(); message("登录文件无效或账户已停用。"); throw Error(); }
    if (input.op === "refresh") fail("设备已撤销、凭据不匹配或账户已停用。");
    fail("权限不足，或邀请已失效。");
  }
  if (response.status === 429) fail("操作过于频繁，请稍后重试。");
  if (response.status === 409) fail("已达数量上限。");
  if (!response.ok) fail("提交失败，请核对输入。");
  return result;
}

async function refresh() {
  snapshot = await request(auth, { op: "list" });
  $("entry").hidden = true;
  $("workspace").hidden = $("account").hidden = false;
  $("name").textContent = snapshot.name;
  $("address").textContent = snapshot.host + ":" + snapshot.port;
  $("expiry").textContent = "证书到期 " + new Date(snapshot.expires).toLocaleDateString("zh-CN");
  $("expiry").classList.toggle("warn", snapshot.expires - Date.now() <= 14 * 86400000);
  $("fingerprint").textContent = snapshot.fingerprint;
  $("role").textContent = snapshot.admin ? "管理员" : "普通成员";
  $("updated").textContent = "更新于 " + new Date().toLocaleTimeString("zh-CN", { hour12: false });
  render();
}

$("serviceId").textContent = "服务编号 " + short(manager);
$("logout").onclick = $("back").onclick = reset;
$("choose").onclick = () => { if (!active) $("credential").click(); };
$("refresh").onclick = () => run(refresh);
window.addEventListener("pagehide", reset);
for (const event of ["pointerdown", "keydown"]) window.addEventListener(event, touch);

$("credential").onchange = () => run(async () => {
  const file = $("credential").files[0];
  $("credential").value = "";
  if (!file) return;
  const start = epoch;
  let value;
  if (file.size <= 2048) {
    try { value = JSON.parse(await file.text()); } catch { /* Invalid file */ }
  }
  if (start !== epoch) return;
  if (value?.version !== 1 || !["login", "invite"].includes(value.kind) || Object.keys(value).length !== 4 ||
      typeof value.secret !== "string" || !/^[a-f0-9]{64}$/.test(value.secret)) fail("请选择有效的登录文件或邀请文件。");
  if (value.manager !== manager) fail("文件属于其他中继。");
  if (value.kind === "login") {
    auth = value;
    try { await refresh(); } catch (error) { if (start === epoch && !snapshot) auth = null; throw error; }
    return;
  }
  pending = value;
  $("choose").hidden = true;
  $("enroll").hidden = false;
  $("username").focus();
});

$("enroll").onsubmit = event => {
  event.preventDefault();
  if (active || !pending || login || !$("username").value.trim()) return;
  const secret = [...crypto.getRandomValues(new Uint8Array(32))].map(b => b.toString(16).padStart(2, "0")).join("");
  login = { version: 1, kind: "login", manager, secret };
  download("clawd-login-" + short(manager) + ".json", login);
  $("username").disabled = $("saveLogin").hidden = true;
  $("redeem").hidden = false;
  $("redeem").focus();
};

$("redeem").onclick = () => run(async () => {
  if (!login || !pending) return;
  const start = epoch;
  try {
    await request(pending, { op: "enroll", name: $("username").value.trim(), secret: login.secret });
  } catch (error) {
    if (start !== epoch) return;
    if (error.display) throw error;
    // The invitation may have been consumed before the connection was lost.
    reset();
    message("绑定结果未知。请先选择刚下载的登录文件核对，勿重复绑定。");
    $("choose").focus();
    return;
  }
  auth = login;
  login = pending = null;
  try { await refresh(); }
  catch {
    if (start === epoch) { reset(); message("绑定已提交，请选择刚下载的登录文件重新登录。"); }
  }
});

function openDialog(title, ...parts) {
  $("dialogTitle").textContent = title;
  $("content").replaceChildren(...parts);
  $("dialogError").hidden = true;
  if (!dialog.open) dialog.showModal();
}

function dismiss() {
  if (active) return;
  if (outstanding?.size) {
    if ($("discard")) { $("discard").focus(); return; }
    const discard = button("放弃下载并关闭", "x", () => { outstanding = null; dismiss(); }, "remove");
    discard.id = "discard";
    $("content").append(discard);
    message("仍有未下载的文件。关闭后无法取回。");
    discard.focus();
    return;
  }
  outstanding = null;
  dialog.close();
  $("content").replaceChildren();
  $("dialogError").textContent = "";
}

$("close").onclick = dismiss;
dialog.oncancel = event => { event.preventDefault(); dismiss(); };

function confirmAction(title, item, op, description) {
  const confirm = button("确认" + title, "ban", () => run(async () => {
    await request(auth, { op, id: item.id });
    dialog.close();
    $("content").replaceChildren();
    await refresh();
    message("操作已完成");
  }), "danger");
  const controls = el("div", undefined, "actions");
  controls.append(button("取消", null, dismiss, "quiet"), confirm);
  const subject = item.name || item.label;
  openDialog(title, el("strong", subject || "邀请"), el("code", item.id), el("p", description), controls);
  controls.firstChild.focus();
}

function entry(icon, name, detail, state, action) {
  const row = el("div", undefined, "record");
  const main = el("div", undefined, "label");
  main.append(el("b", name), el("code", detail));
  row.append(el("i", undefined, icon), main, state);
  if (action) row.append(action);
  return row;
}

function render() {
  if (!snapshot) return;
  if (!snapshot.admin) view = "routes";
  $("newDevice").hidden = view !== "routes";
  $("newInvite").hidden = !snapshot.admin || view === "routes";
  $("pageTitle").textContent = sections[view];
  for (const button of sectionButtons) {
    button.hidden = !snapshot.admin && button.dataset.view !== "routes";
    if (view === button.dataset.view) button.setAttribute("aria-current", "page");
    else button.removeAttribute("aria-current");
  }
  $("routeCount").textContent = snapshot.routes.length;
  $("memberCount").textContent = snapshot.members?.length ?? "";
  $("inviteCount").textContent = snapshot.invites?.length ?? "";
  const rows = snapshot[view].map(item => {
    if (view === "routes") {
      const status = item.active ? item.active + " 条连接" : item.waiting ? "电脑已连接" : "离线";
      const controls = el("div", undefined, "actions device-actions");
      if (snapshot.canRefresh) controls.append(button("更新证书", "refresh-cw", () => renewDevice(item), "quiet"));
      controls.append(button("撤销", "ban", () => confirmAction("撤销设备", item, "remove",
          "此路由的所有连接将断开。原手机和电脑配置将失效。"), "remove"));
      return entry("monitor", item.label, item.id, el("span", status, item.active || item.waiting ? "online" : "offline"),
        controls);
    }
    if (view === "members") return entry("users", item.name, item.id,
      el("span", item.disabled ? "已停用" : item.devices + " 台设备", item.disabled ? "offline" : ""),
      item.disabled ? null : button("停用", "ban", () => confirmAction("停用成员", item, "disable",
        "登录文件及该成员的 " + item.devices + " 台设备配置将失效。此操作无法撤回。"), "remove"));
    return entry("ticket", "邀请 " + short(item.id), item.id, el("span", time(item.expires) + " 到期"),
      button("撤回", "ban", () => confirmAction("撤回邀请", item, "cancel", "此邀请将无法再用于绑定账户。"), "remove"));
  });
  if (!rows.length) {
    const empty = el("div", undefined, "empty");
    empty.append(el("i", undefined, { routes: "monitor", members: "users", invites: "ticket" }[view]),
      el("p", { routes: "还没有设备", members: "还没有成员", invites: "没有待领取的邀请" }[view]));
    rows.push(empty);
  }
  $("results").replaceChildren(...rows);
}

for (const tab of sectionButtons) tab.onclick = () => {
  if (active) return;
  view = tab.dataset.view;
  message();
  render();
};

function offerFiles(title, text, files) {
  outstanding = new Set(files.map(([name]) => name));
  const controls = el("div", undefined, "files");
  for (const [name, value] of files) {
    const link = button(name, "download", () => {
      download(name, value);
      link.firstChild.className = "check";
      link.classList.add("saved");
      outstanding.delete(name);
      $("discard")?.remove();
      message();
    });
    controls.append(link);
  }
  openDialog(title, el("p", text), controls, button("完成", null, dismiss, "primary"));
}

function offerProfiles(desktop, android, ca, renewed = false) {
  const suffix = "-" + desktop.route.slice(0, 12) + (renewed ? "-" + desktop.fingerprint.slice(0, 8) : "");
  const caFile = "desktop-ca" + suffix + ".pem";
  offerFiles(renewed ? "证书已更新" : "设备配置", renewed ? "SHA-256 · " + desktop.fingerprint : "仅本次可下载。请妥善保管这三个文件。",
    [["desktop" + suffix + ".json", { ...desktop, caFile }], [caFile, ca], ["android" + suffix + ".json", android]]);
}

async function sha256(bytes) {
  const value = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(value)].map(b => b.toString(16).padStart(2, "0")).join("");
}

function renewDevice(item) {
  if (active) return;
  const form = el("form");
  const field = el("input");
  field.type = "file";
  field.accept = ".json";
  field.id = "profiles";
  field.multiple = field.required = true;
  const caption = el("label", "原电脑配置与手机配置 · 两份 JSON");
  caption.htmlFor = field.id;
  const apply = button("核对并更新", "refresh-cw", null, "primary");
  apply.type = "submit";
  form.append(caption, field, apply);
  form.onsubmit = event => {
    event.preventDefault();
    void run(async () => {
      const start = epoch;
      const files = [...field.files];
      field.value = "";
      if (files.length !== 2 || files.some(file => !file.size || file.size > 4096)) fail("需要两份有效的设备配置。");
      let profiles;
      try { profiles = await Promise.all(files.map(async file => JSON.parse(await file.text()))); }
      catch { fail("配置文件格式错误。"); }
      if (start !== epoch) return;
      const hex = value => typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
      const desktop = profiles.find(p => hex(p?.offerSecret));
      const android = profiles.find(p => hex(p?.dialSecret));
      if (!desktop || !android || !hex(android.desktopPin) || typeof desktop.caFile !== "string" ||
          profiles.some(p => p.version !== 1 || Object.keys(p).length !== 7 || p.route !== item.id ||
            p.host !== snapshot.host || p.port !== snapshot.port || !hex(p.fingerprint)) ||
          desktop.fingerprint !== android.fingerprint) fail("两份配置需要属于当前设备和同一证书版本。");
      if (desktop.fingerprint === snapshot.fingerprint) fail("配置已使用当前证书。");
      const encode = new TextEncoder();
      const [offerDigest, dialDigest] = await Promise.all([desktop.offerSecret, android.dialSecret].map(
        secret => sha256(encode.encode(secret))));
      if (start !== epoch) return;
      const current = await request(auth, { op: "refresh", id: item.id, offerDigest, dialDigest });
      const pem = /^-----BEGIN CERTIFICATE-----\s+([A-Za-z0-9+/=\s]+)-----END CERTIFICATE-----\s*$/.exec(current.ca);
      if (!pem || current.id !== item.id || current.host !== snapshot.host || current.port !== snapshot.port ||
          current.fingerprint !== snapshot.fingerprint ||
          await sha256(Uint8Array.from(atob(pem[1]), char => char.charCodeAt(0))) !== current.fingerprint) {
        fail("服务证书已变更或校验失败。请刷新设备列表。");
      }
      if (start !== epoch || !form.isConnected) return;
      const { fingerprint } = current;
      offerProfiles({ ...desktop, fingerprint }, { ...android, fingerprint }, current.ca, true);
    });
  };
  openDialog("更新证书", el("strong", item.label), el("code", item.id), form);
  field.focus();
}

$("newInvite").onclick = () => run(async () => {
  const { id, invite, expires } = await request(auth, { op: "invite" });
  view = "invites";
  offerFiles("邀请已签发", time(expires) + " 到期，仅限一人领取。",
    [["clawd-invite-" + short(id) + ".json", invite]]);
  await refresh();
});

$("newDevice").onclick = () => {
  if (active) return;
  const form = el("form");
  form.autocomplete = "off";
  const label = el("input");
  label.id = "deviceName";
  label.maxLength = 40;
  const pin = el("textarea");
  pin.rows = 3;
  pin.id = "devicePin";
  pin.spellcheck = false;
  for (const [field, text] of [[label, "设备名称"], [pin, "电脑配对指纹 · SHA-256"]]) {
    const caption = el("label", text);
    caption.htmlFor = field.id;
    field.required = true;
    form.append(caption, field);
  }
  const create = button("生成配置", "key-round", null, "primary");
  create.type = "submit";
  form.append(create);
  form.onsubmit = event => {
    event.preventDefault();
    void run(async () => {
      const fingerprint = pin.value.trim().toLowerCase().replaceAll(":", "");
      if (!label.value.trim() || !/^[a-f0-9]{64}$/.test(fingerprint)) fail("请核对设备名称和 64 位电脑指纹。");
      const { desktop, android, ca } = await request(auth, { op: "add", label: label.value.trim(), pin: fingerprint });
      offerProfiles(desktop, android, ca);
      await refresh();
    });
  };
  openDialog("添加设备", form);
  label.focus();
};
