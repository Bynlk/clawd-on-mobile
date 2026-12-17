"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { execFileSync } = require("node:child_process");
const { SHA } = require("../build");

const renderer = fs.readFileSync(path.join(__dirname, "../host/renderer.js"), "utf8");
const scripts = ["settings-i18n", "settings-size-slider", "settings-ui-core", "settings-icons"]
  .map(name => execFileSync("git", ["show", SHA + ":src/" + name + ".js"], {
    cwd: __dirname, encoding: "utf8", maxBuffer: 4 * 1024 * 1024,
  }));
const manager = "companion-plugins";
const android = "companion-android";
const tick = () => new Promise(resolve => setImmediate(resolve));
const state = (revision, status) => ({
  revision, status, enabled: ["running", "starting"].includes(status),
  version: "0.1.0", error: status === "error" ? "PROCESS_EXIT" : null,
});

// Keep the real upstream switch, translation, navigation and rendering logic.
// Only the document and Electron bridge are substituted.
function setup(overrides = {}) {
  const listeners = {};
  class Element {
    constructor(tagName) {
      this.tagName = tagName;
      this.children = [];
      this.attributes = {};
      this.dataset = {};
      this.listeners = {};
      this.classList = { toggle() {}, add() {} };
    }
    appendChild(child) { this.children.push(child); }
    setAttribute(name, value) { this.attributes[name] = value; }
    removeAttribute(name) { delete this.attributes[name]; }
    getAttribute(name) { return this.attributes[name]; }
    addEventListener(name, fn) { this.listeners[name] = fn; }
    removeEventListener(name) { delete this.listeners[name]; }
    focus() { context.document.activeElement = this; }
    all() { return [this, ...this.children.flatMap(child => child.all())]; }
  }
  const panel = new Element("div");
  const writes = [];
  let rerenders = 0;
  let subscriptions = 0;
  const bridge = {
    snapshot: async () => state(0, "disabled"),
    setEnabled: async enabled => {
      writes.push(enabled);
      return state(writes.length, enabled ? "running" : "disabled");
    },
    onChange(fn) {
      subscriptions++;
      listeners.change = fn;
      return () => { subscriptions--; };
    },
    ...overrides,
  };
  const context = vm.createContext({
    navigator: { platform: "Win32" },
    document: { createElement: tag => new Element(tag), getElementById: () => null },
    window: { companionPlugins: bridge, addEventListener(name, fn) { listeners[name] = fn; } },
  });
  for (const script of [...scripts, renderer]) vm.runInContext(script, context);
  const core = context.ClawdSettingsCore;
  core.state.snapshot = { lang: "zh" };
  core.tabs.general = {};
  core.ops.installRenderHooks({ content() {
    rerenders++;
    core.ops.clearMountedControls();
    panel.children = [];
    core.tabs[core.state.activeTab]?.render?.(panel);
  } });
  const sidebar = [{ id: "general" }];
  const init = () => context.CompanionSettings.init(core, sidebar);
  init();
  return {
    core, init, listeners, sidebar, writes, subscriptions: () => subscriptions, renders: () => rerenders,
    focused: () => context.document.activeElement,
    control: () => panel.all().find(node => node.getAttribute("data-settings-focus-key") === "companion-toggle"),
    text: () => panel.all().map(node => node.textContent).join(" "),
    select: core.ops.selectTab,
  };
}

test("missing bridge leaves the original navigation and tabs untouched", () => {
  const ui = setup({ snapshot: undefined });
  assert.deepEqual(ui.sidebar, [{ id: "general" }]);
  assert.equal(ui.core.tabs[manager], undefined);
  assert.equal(ui.subscriptions(), 0);
});

test("upstream vertical tabs support keyboard navigation into the dynamic Android page", async () => {
  const ui = setup();
  await tick();
  ui.listeners.change(state(1, "running"));
  const nav = ui.core.helpers.buildTabs({
    id: "settings-navigation", ariaLabel: "Settings", orientation: "vertical",
    options: ui.sidebar.map(tab => ({ value: tab.id, label: ui.core.helpers.t(tab.labelKey || "sidebarGeneral") })),
    onChange: ui.select,
  });
  const press = key => ui.focused().listeners.keydown({ key, currentTarget: ui.focused(), preventDefault() {} });
  nav.focus(manager);
  press("ArrowDown");
  assert.equal(ui.focused().dataset.value, android);
  assert.equal(nav.getValue(), "general", "moving focus alone does not activate a page");
  press("Enter");
  assert.equal(ui.core.state.activeTab, android);
  assert.equal(nav.panels.get(android).hidden, false);
  assert.equal(ui.control().getAttribute("aria-checked"), "true");
  nav.dispose();
});

test("Enter enables once, Space disables from Android and returns to the manager", async () => {
  const ui = setup();
  ui.init();
  await tick();
  assert.equal(ui.subscriptions(), 1);
  assert.equal(ui.renders(), 0);
  ui.select(manager);
  assert.match(ui.text(), /仅本次运行/);
  assert.equal(ui.control().getAttribute("aria-checked"), "false");
  ui.control().listeners.keydown({ key: "Enter" });
  ui.control().listeners.click();
  await tick();
  assert.deepEqual(ui.writes, [true]);
  ui.listeners.change(state(1, "running"));
  assert.equal(ui.sidebar.filter(tab => tab.id === android).length, 1);
  ui.select(android);
  assert.match(ui.text(), /扫码配对/);
  ui.control().listeners.keydown({ key: " " });
  await tick();
  assert.deepEqual(ui.writes, [true, false]);
  assert.equal(ui.core.state.activeTab, manager);
  assert.equal(ui.core.tabs[android], undefined);
  assert.equal(ui.sidebar.length, 2);
  ui.listeners.beforeunload();
  assert.equal(ui.subscriptions(), 0);
  ui.listeners.change(state(3, "running"));
  assert.equal(ui.sidebar.length, 2);
});

test("older bootstrap response cannot overwrite newer events; crash can be retried", async () => {
  const ui = setup({ setEnabled: async () => state(4, "running") });
  ui.listeners.change(state(1, "starting"));
  assert.equal(ui.sidebar.length, 2);
  ui.listeners.change(state(2, "running"));
  await tick();
  assert.equal(ui.sidebar.length, 3);
  assert.equal(ui.renders(), 0, "do not remount unrelated settings");
  ui.select(android);
  ui.listeners.change(state(3, "error"));
  assert.equal(ui.core.state.activeTab, manager);
  assert.match(ui.text(), /重试/);
  assert.match(ui.text(), /PROCESS_EXIT/);
  ui.control().listeners.click();
  await tick();
  assert.equal(ui.control().getAttribute("aria-checked"), "true");
  for (const lang of ["en", "zh", "ja", "es", "ko"]) {
    ui.core.state.snapshot.lang = lang;
    assert.notEqual(ui.core.helpers.t("companionPlugins"), "companionPlugins");
    assert.notEqual(ui.core.helpers.t("companionAndroid"), "companionAndroid");
  }
});

test("bridge failures show a safe read retry without silently repeating a write", async () => {
  let attempts = 0;
  const ui = setup({ setEnabled: async () => { attempts++; throw new Error("sensitive details"); } });
  await tick();
  ui.select(manager);
  ui.control().listeners.click();
  await tick();
  assert.match(ui.text(), /无法确认插件状态/);
  assert.doesNotMatch(ui.text(), /sensitive details/);
  ui.control().listeners.click();
  await tick();
  assert.equal(attempts, 1);
  assert.equal(ui.control().getAttribute("aria-checked"), "false");
});

test("withdrawal IPC error explains the outage and permission recovery", async () => {
  const ui = setup();
  await tick();
  ui.select(manager);
  ui.listeners.change({ ...state(5, "error"), error: "REVOCATION_IPC_FAILED" });
  assert.match(ui.text(), /所有手机暂时断开/);
  assert.match(ui.text(), /重新核对权限/);
  assert.match(ui.text(), /重试/);
});
