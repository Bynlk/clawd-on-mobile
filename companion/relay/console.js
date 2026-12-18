"use strict";

const fs = require("node:fs");
const path = require("node:path");

const files = new Map([
  ["/", ["text/html; charset=utf-8", "index.html"]],
  ["/console.js", ["text/javascript; charset=utf-8", "console.js"]],
  ["/console.css", ["text/css; charset=utf-8", "console.css"]],
  ["/icon.png", ["image/png", "../../../assets/icon.png"]],
]);
for (const icon of ["log-out", "monitor", "server", "refresh-cw", "file-key", "key-round", "download",
  "user-round-plus", "ban", "users", "plus", "x", "shield-check", "ticket", "check", "chevron-down"]) {
  files.set("/icons/" + icon + ".svg", ["image/svg+xml", "lucide/icons/" + icon + ".svg"]);
}

function serveConsole(req, res, identity) {
  const asset = files.get(req.url);
  res.setHeader("Cache-Control", "no-store");
  res.setHeader("X-Content-Type-Options", "nosniff");
  res.setHeader("X-Frame-Options", "DENY");
  res.setHeader("Referrer-Policy", "no-referrer");
  res.setHeader("Cross-Origin-Resource-Policy", "same-origin");
  res.setHeader("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; " +
    "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'; object-src 'none'");
  const site = req.headers["sec-fetch-site"];
  if (site && !["same-origin", "none"].includes(site)) return res.writeHead(403).end();
  if (!asset) return res.writeHead(404).end();
  fs.readFile(path.join(__dirname, "console", asset[1]), (error, bytes) => {
    if (error) return res.writeHead(503).end();
    res.writeHead(200, { "Content-Type": asset[0] });
    res.end(req.url === "/" ? bytes.toString("utf8").replace("MANAGER_ID", identity) : bytes);
  });
}

module.exports = { serveConsole };
