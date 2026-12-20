"use strict";

// Run with an isolated playwright-core installation and a local Edge browser.
const { chromium } = require("playwright-core");
const assert = require("node:assert/strict");
const crypto = require("node:crypto");
const fs = require("node:fs");
const net = require("node:net");
const os = require("node:os");
const path = require("node:path");
const { once } = require("node:events");
const { initManager, startManager } = require("../relay/manager");
const { readDesktopRelay, readPhoneRelay } = require("../relay/desktop-config");
const { connectRelay } = require("../relay/client");

async function capture(page, target, width, height = 840) {
  await page.setViewportSize({ width, height });
  const image = await page.screenshot({ path: target, fullPage: true });
  const layout = await page.evaluate(async pixels => {
    const bitmap = await createImageBitmap(new Blob([new Uint8Array(pixels)], { type: "image/png" }));
    const canvas = document.createElement("canvas");
    canvas.width = bitmap.width;
    canvas.height = bitmap.height;
    const context = canvas.getContext("2d");
    context.drawImage(bitmap, 0, 0);
    const data = context.getImageData(0, 0, bitmap.width, bitmap.height).data;
    let ink = 0;
    for (let i = 0; i < data.length; i += 4) if (data[i] < 150 && data[i+1] < 160) ink++;
    const controls = [...document.querySelectorAll("button, input, textarea, code, img")].filter(el => el.offsetWidth > 0);
    const outside = controls.filter(el => {
      const box = el.getBoundingClientRect();
      return box.left < -1 || box.right > innerWidth + 1 || el.tagName === "IMG" && !el.naturalWidth;
    });
    const overflowing = controls.filter(el => el.tagName === "BUTTON" && el.scrollWidth > el.clientWidth + 1);
    return { ink, width: document.documentElement.scrollWidth, outside: outside.length, overflow: overflowing.length };
  }, [...image]);
  assert.ok(layout.ink > 500);
  assert.equal(layout.width, width);
  assert.equal(layout.outside + layout.overflow, 0);
}

async function download(page, button, file) {
  const pending = page.waitForEvent("download");
  await button.click();
  const item = await pending;
  await item.saveAs(file);
  await item.delete();
  return item.suggestedFilename();
}

async function main() {
  const temp = fs.mkdtempSync(path.join(os.tmpdir(), "console-test-"));
  const file = name => path.join(temp, name);
  let browser, manager;
  const work = path.join(__dirname, "../.work");
  fs.mkdirSync(work, { recursive: true });
  const screens = fs.mkdtempSync(path.join(work, "console-check-"));
  const shot = (page, name, width, height) => capture(page, path.join(screens, name + ".png"), width, height);
  const failures = [];
  try {
    const probe = net.createServer().listen(0, "127.0.0.1");
    await once(probe, "listening");
    const port = probe.address().port;
    await new Promise(resolve => probe.close(resolve));
    initManager(file("private"), "127.0.0.1", port);
    manager = await startManager(file("private"), 0);
    const url = "http://127.0.0.1:" + manager.port;
    browser = await chromium.launch({ channel: process.env.CLAWD_BROWSER || "msedge", headless: true });
    const open = async () => {
      const page = await browser.newPage({ locale: "zh-CN", acceptDownloads: true });
      page.setDefaultTimeout(7000);
      page.on("pageerror", error => failures.push(error.name));
      page.on("response", res => { if (res.status() >= 400 && !res.url().endsWith("/api")) failures.push("asset"); });
      await page.route("**/*", route => {
        const requestUrl = new URL(route.request().url());
        if (requestUrl.origin === url) return route.continue();
        failures.push("external");
        return route.abort();
      });
      await page.goto(url);
      return page;
    };
    const admin = await open();
    await shot(admin, "entry", 1280);
    let submitted = 0;
    admin.on("request", req => { if (req.method() === "POST") submitted++; });
    await admin.locator("#credential").setInputFiles({ name: "wrong.json", mimeType: "application/json",
      buffer: Buffer.from(JSON.stringify({ version: 1, manager: "f".repeat(32), kind: "login", secret: "a".repeat(64) })) });
    await admin.getByText("文件属于其他中继。").waitFor();
    assert.equal(submitted, 0);
    const enroll = async (page, invite, name, out) => {
      await page.locator("#credential").setInputFiles(invite);
      await page.locator("#username").fill(name);
      await download(page, page.locator("#saveLogin"), out);
      await page.locator("#redeem").click();
      await page.locator("#workspace").waitFor();
      assert.equal(await page.locator("#name").innerText(), name);
    };
    await enroll(admin, manager.bootstrapFile, "管理员", file("owner.json"));
    await shot(admin, "empty", 320, 650);
    await admin.reload();
    assert.ok(await admin.locator("#entry").isVisible());
    await admin.locator("#credential").setInputFiles(file("owner.json"));
    await admin.locator("#newDevice").click();
    await admin.locator("#deviceName").fill("工作台 <i>测试</i>");
    await admin.locator("#devicePin").fill("00");
    await admin.locator("#content .primary").click();
    await admin.locator("#dialogError").waitFor();
    const pin = crypto.randomBytes(32).toString("hex");
    await admin.locator("#devicePin").fill(pin);
    await shot(admin, "dialog", 320, 650);
    await admin.locator("#content .primary").click();
    await admin.locator(".files").waitFor();
    await admin.keyboard.press("Escape");
    await admin.locator("#discard").waitFor();
    const [pcFile, caFile, phoneFile] = await admin.locator(".files button").allTextContents();
    assert.match(pcFile, /^desktop-[a-f0-9]{12}\.json$/);
    assert.match(caFile, /^desktop-ca-[a-f0-9]{12}\.pem$/);
    assert.match(phoneFile, /^android-[a-f0-9]{12}\.json$/);
    for (const name of [pcFile, caFile, phoneFile]) {
      assert.equal(await download(admin, admin.getByRole("button", { name, exact: true }), file(name)), name);
    }
    const config = readDesktopRelay(file(pcFile));
    const phone = readPhoneRelay(file(phoneFile));
    assert.equal(phone.desktopPin, pin);
    const sockets = await Promise.all([connectRelay({ ...config, role: "offer", timeoutMs: 2000 }),
      connectRelay({ ...config, role: "dial", secret: phone.dialSecret, timeoutMs: 2000 })]);
    await admin.getByRole("button", { name: "完成" }).click();
    await admin.locator("#refresh").click();
    await admin.getByText("1 条连接").waitFor();
    await admin.locator("summary").click();
    assert.equal(await admin.locator(".record b i").count(), 0);
    for (const width of [320, 390, 820, 1440]) await shot(admin, "devices-" + width, width);
    const update = admin.getByRole("button", { name: "更新证书", exact: true });
    const legacy = async route => {
      const response = await route.fetch();
      const data = await response.json();
      delete data.canRefresh;
      await route.fulfill({ response, json: data });
    };
    await admin.route(url + "/api", legacy);
    await admin.locator("#refresh").click();
    await update.waitFor({ state: "detached" });
    await admin.unroute(url + "/api", legacy);
    await admin.locator("#refresh").click();
    await update.waitFor();
    const validate = admin.getByRole("button", { name: "核对并更新" });
    const submitFiles = async files => {
      await admin.locator("#profiles").setInputFiles(files);
      await validate.click();
    };
    await update.click();
    const before = submitted;
    await submitFiles([file(pcFile), file(pcFile)]);
    await admin.getByText("两份配置需要属于当前设备和同一证书版本。").waitFor();
    await submitFiles([file(pcFile), file(phoneFile)]);
    await admin.getByText("配置已使用当前证书。").waitFor();
    assert.equal(submitted, before);
    await admin.keyboard.press("Escape");
    const managementPort = manager.port;
    for (const socket of sockets) socket.destroy();
    await manager.close();
    const rotate = require("../relay/managed-cert").rotateCertificate;
    const renewed = await rotate(file("private"));
    manager = await startManager(file("private"), managementPort);
    await admin.locator("#refresh").click();
    await admin.getByText(renewed.current.fingerprint, { exact: true }).waitFor();
    await update.click();
    await shot(admin, "renew", 320, 680);
    let checked = 0;
    admin.on("request", req => {
      if (req.method() !== "POST") return;
      const body = req.postData() || "";
      if (body.includes(config.secret) || body.includes(phone.dialSecret) || body.includes(phone.desktopPin)) failures.push("leak");
      const input = JSON.parse(body);
      if (input.op === "refresh") {
        checked++;
        if (Object.keys(input).sort().join(",") !== "dialDigest,id,offerDigest,op") failures.push("fields");
      }
    });
    const wrong = { ...phone, dialSecret: "1".repeat(64) };
    fs.writeFileSync(file("wrong.json"), JSON.stringify(wrong));
    await submitFiles([file("wrong.json"), file(pcFile)]);
    await admin.getByText("设备已撤销、凭据不匹配或账户已停用。").waitFor();
    const stale = async route => {
      const response = await route.fetch();
      const data = await response.json();
      await route.fulfill({ response, json: { ...data, fingerprint: config.fingerprint } });
    };
    await admin.route(url + "/api", stale);
    await submitFiles([file(phoneFile), file(pcFile)]);
    await admin.getByText("服务证书已变更或校验失败。请刷新设备列表。").waitFor();
    await admin.unroute(url + "/api", stale);
    await submitFiles([file(phoneFile), file(pcFile)]);
    await admin.locator(".files").waitFor();
    assert.equal(checked, 3);
    await shot(admin, "updated", 320, 680);
    const names = await admin.locator(".files button").allTextContents();
    assert.equal(names.length, 3);
    for (const name of names) {
      assert.ok(name.includes("-" + renewed.current.fingerprint.slice(0, 8)));
      await download(admin, admin.getByRole("button", { name, exact: true }), file(name));
    }
    const refreshed = readDesktopRelay(file(names[0]));
    const updatedPhone = readPhoneRelay(file(names[2]));
    assert.equal(refreshed.fingerprint, renewed.current.fingerprint);
    assert.equal(refreshed.secret, config.secret);
    assert.deepEqual(updatedPhone, { ...phone, fingerprint: refreshed.fingerprint });
    const newPair = await Promise.all([connectRelay({ ...refreshed, role: "offer", timeoutMs: 2000 }),
      connectRelay({ ...refreshed, role: "dial", secret: updatedPhone.dialSecret, timeoutMs: 2000 })]);
    const seen = once(newPair[1], "data", { signal: AbortSignal.timeout(2000) });
    newPair[0].write("updated");
    assert.equal((await seen)[0].toString(), "updated");
    await admin.getByRole("button", { name: "完成" }).click();
    await admin.setViewportSize({ width: 1100, height: 840 });
    await admin.getByRole("button", { name: "撤销", exact: true }).click();
    await admin.keyboard.press("Escape");
    assert.equal(await admin.locator(".record").count(), 1);
    await admin.locator(".remove").click();
    await admin.locator("#modal .danger").click();
    await admin.locator(".empty").waitFor();
    for (const socket of newPair) socket.destroy();
    await admin.locator('[data-view="members"]').click();
    await admin.locator("#newInvite").click();
    await download(admin, admin.locator(".files button"), file("invite.json"));
    await admin.locator("#close").click();
    const user = await open();
    let enrollments = 0;
    await user.route(url + "/api", async route => {
      if (route.request().postDataJSON().op !== "enroll") return route.fallback();
      enrollments++;
      const response = await route.fetch();
      assert.equal(response.status(), 200);
      await route.abort("failed");
    });
    await user.locator("#credential").setInputFiles(file("invite.json"));
    await user.locator("#username").fill("协作成员");
    await download(user, user.locator("#saveLogin"), file("login.json"));
    await user.locator("#redeem").click();
    await user.locator("#status:not([hidden])").waitFor();
    assert.equal(await user.locator("#redeem").isVisible(), false, "lost receipt must retire enrollment");
    assert.match(await user.locator("#status").textContent(), /绑定结果未知.*登录文件/);
    assert.equal(await user.locator("#username").inputValue(), "");
    await user.locator("#credential").setInputFiles(file("login.json"));
    await user.locator("#workspace").waitFor();
    assert.equal(await user.locator("#name").innerText(), "协作成员");
    assert.equal(enrollments, 1);
    assert.equal(await user.locator("nav button:visible").count(), 1);
    await admin.locator("#refresh").click();
    await admin.locator("#inviteCount").getByText("0", { exact: true }).waitFor().catch(async () => {
      assert.equal(await admin.locator("#inviteCount").textContent(), "0");
    });
    await admin.locator('[data-view="members"]').click();
    await admin.getByText("协作成员").waitFor();
    await shot(admin, "members", 1100);
    await admin.locator(".remove").click();
    await admin.locator("#modal .danger").click();
    await admin.getByText("已停用").waitFor();
    await user.locator("#refresh").click();
    await user.locator("#entry").waitFor();
    await admin.locator("#newInvite").click();
    await admin.locator(".files").waitFor();
    await admin.locator("#close").click();
    await admin.locator("#discard").click();
    await admin.locator(".remove").click();
    await admin.locator("#modal .danger").click();
    await admin.locator(".empty").waitFor();
    const redacted = await admin.content();
    for (const value of [config.secret, phone.dialSecret, JSON.parse(fs.readFileSync(file("owner.json"))).secret]) {
      assert.ok(!redacted.includes(value));
    }
    assert.equal(await admin.evaluate(() => localStorage.length + sessionStorage.length), 0);
    const refresh = Promise.withResolvers();
    const finish = Promise.withResolvers();
    const held = async route => {
      const result = await route.fetch();
      refresh.resolve();
      await finish.promise;
      await route.fulfill({ response: result }).catch(() => {});
    };
    await admin.route(url + "/api", held);
    await admin.locator("#refresh").click();
    await refresh.promise;
    await admin.locator("#logout").click();
    finish.resolve();
    await admin.unroute(url + "/api", held);
    assert.ok(await admin.locator("#entry").isVisible());
    await admin.clock.install();
    await admin.locator("#credential").setInputFiles(file("owner.json"));
    await admin.locator("#workspace").waitFor();
    await admin.clock.fastForward(601000);
    await admin.getByText("已因长时间未操作退出。").waitFor();
    assert.ok(await admin.locator("#entry").isVisible());
    assert.equal(await admin.locator("#name").textContent(), "");
    assert.equal(await admin.locator("#fingerprint").textContent(), "");
    assert.deepEqual(failures, []);
    console.log("Console browser checks passed:", path.basename(screens));
  } finally {
    await browser?.close();
    await manager?.close();
    fs.rmSync(temp, { recursive: true, force: true });
  }
}

main().catch(error => { console.error(error.stack); process.exitCode = 1; });
