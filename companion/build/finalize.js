"use strict";

const fs = require("node:fs");
const delays = [25, 50, 100, 200, 400, 800];

// The builder is synchronous. Retry only the final rename, never the injection.
function finalize(temp, root, platform = process.platform, wait = sleep) {
  for (let i = 0; ; i++) {
    if (fs.lstatSync(root, { throwIfNoEntry: false })) {
      throw Object.assign(new Error("Build output already exists: " + root), { code: "EEXIST" });
    }
    try {
      return fs.renameSync(temp, root);
    } catch (error) {
      if (platform !== "win32" || i === delays.length ||
          !["EPERM", "EBUSY", "EACCES"].includes(error.code)) throw error;
      wait(delays[i]);
    }
  }
}

function sleep(ms) {
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms);
}

module.exports = finalize;
