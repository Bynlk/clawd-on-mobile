"use strict";

const fs = require("node:fs");
const path = require("node:path");

const invalid = /[\p{Cc}\p{Cf}\p{Cs}:*?"<>|]/u;
const windowsDevice = /^(?:con|prn|aux|nul|conin\$|conout\$|(?:com|lpt)[0-9¹²³])$/i;

function projectRoot(cwd) {
  if (typeof cwd !== "string" || !path.isAbsolute(cwd) || /^[\\/]{2}/.test(cwd)) throw Error("Invalid project root");
  const root = fs.realpathSync.native(cwd);
  if (!fs.statSync(root).isDirectory() || /^[\\/]{2}/.test(root)) throw Error("Invalid project root");
  return root;
}

function projectFileReference(root, selected) {
  if (!path.isAbsolute(selected) || /^[\\/]{2}/.test(selected)) throw Error("Expected local file");
  const file = fs.realpathSync.native(selected);
  const relative = path.relative(root, file).split(path.sep).join("/");
  if (!relative || relative.length > 240 || relative.startsWith("~") || invalid.test(relative) ||
      relative.split("/").some(part => !part || part !== part.trim() || part.endsWith(".") ||
        windowsDevice.test(part.split(".")[0].trimEnd())) || !fs.statSync(file).isFile()) {
    throw Error("Choose a regular file inside the project");
  }
  return relative;
}

async function chooseProjectReference(win, scope, current, { app, dialog } = require("electron")) {
  const zh = app.getLocale().startsWith("zh");
  const root = projectRoot(scope.cwd);
  const chosen = await dialog.showOpenDialog(win, {
    title: zh ? "选择当前项目内的文件" : "Choose a file in this project",
    defaultPath: root, properties: ["openFile"],
  });
  if (!current() || chosen.canceled || chosen.filePaths.length !== 1) return;
  let reference;
  try {
    if (projectRoot(scope.cwd) !== root) throw Error("Project changed");
    reference = projectFileReference(root, chosen.filePaths[0]);
  } catch {
    if (current()) await dialog.showMessageBox(win, { type: "warning",
      message: zh ? "无法确认此项目文件" : "Could not verify this project file",
      detail: zh ? "请选择项目目录内的普通文件。" : "Choose a regular file inside the project directory." });
    return;
  }
  if (!current()) return;
  await dialog.showMessageBox(win, { type: "info",
    message: zh ? "已核对项目相对路径" : "Verified project-relative path",
    detail: (zh ? "可在手机当前会话的项目路径入口输入。尚未分享或发送。"
      : "You can enter this in the phone’s project path field. Nothing has been shared or sent.") + "\n\n" + reference });
}

module.exports = { projectRoot, projectFileReference, chooseProjectReference };
