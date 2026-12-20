"use strict";

const { readRegular } = require("../relay/files");

function text(value, max) {
  return typeof value === "string" && value.length > 0 && value.length <= max &&
    value === value.trim() && value.isWellFormed() && !/[\p{Cc}\p{Cf}]/u.test(value);
}

function fields(value, expected) {
  return value !== null && typeof value === "object" && !Array.isArray(value) &&
    Object.keys(value).sort().join(",") === expected;
}

function parseManifestPreview(bytes) {
  if (bytes.length > 8192) throw Error("Invalid preview manifest");
  const value = JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes));
  if (!fields(value, "api,description,id,name,permissions,settings,version") ||
      value.api !== 1 || typeof value.id !== "string" || !/^[a-z][a-z0-9-]{1,47}$/.test(value.id) ||
      value.id === "android" || typeof value.version !== "string" || !/^\d{1,4}\.\d{1,4}\.\d{1,4}$/.test(value.version) ||
      !text(value.name, 72) || !text(value.description, 240) || !Array.isArray(value.permissions) ||
      value.permissions.length !== 0 || !Array.isArray(value.settings) || value.settings.length > 8 ||
      !value.settings.every(row => fields(row, "label,text") && text(row.label, 72) && text(row.text, 240))) {
    throw Error("Invalid preview manifest");
  }
  return value;
}

async function previewPlugin(win, current) {
  const { app, dialog } = require("electron");
  const zh = app.getLocale().startsWith("zh");
  const choice = await dialog.showOpenDialog(win, {
    title: zh ? "选择声明式插件预览文件" : "Choose a declarative plugin preview",
    filters: [{ name: "JSON", extensions: ["json"] }], properties: ["openFile"],
  });
  if (!current() || choice.canceled || choice.filePaths.length !== 1) return;
  let preview;
  try {
    const file = choice.filePaths[0];
    if (process.platform === "win32" && /^[\\/]{2}/.test(file)) throw Error("Expected a local file");
    preview = parseManifestPreview(readRegular(file, 8192));
  } catch {
    if (current()) await dialog.showMessageBox(win, { type: "warning",
      message: zh ? "无法预览此插件清单" : "This plugin manifest cannot be previewed",
      detail: zh ? "请选择不含入口和权限的 API 1 预览文件。" : "Choose an API 1 preview file without an entry point or permissions." });
    return;
  }
  if (!current()) return;
  await dialog.showMessageBox(win, {
    type: "info",
    message: preview.name,
    detail: [
      zh ? "本地预览 · 来源未核实 · 未安装" : "Local preview · Source unverified · Not installed",
      preview.id + " · " + preview.version,
      preview.description,
      ...preview.settings.map(row => row.label + " · " + row.text),
    ].join("\n\n"),
  });
}

module.exports = { parseManifestPreview, previewPlugin };
