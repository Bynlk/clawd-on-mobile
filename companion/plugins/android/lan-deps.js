"use strict";

// The build stages the same locked packages alongside the built-in plugin.
const fs = require("node:fs");
const path = require("node:path");
const modules = fs.existsSync(path.join(__dirname, "vendor")) ? "vendor" : "../../build/node_modules";
module.exports = {
  forge: require(path.join(__dirname, modules, "node-forge")),
  qr: require(path.join(__dirname, modules, "qrcode-generator")),
};
