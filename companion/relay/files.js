"use strict";

const fs = require("node:fs");

function readRegular(file, limit) {
  const fd = fs.openSync(file, fs.constants.O_RDONLY | (fs.constants.O_NONBLOCK || 0));
  try {
    const stat = fs.fstatSync(fd);
    if (!stat.isFile() || stat.size < 1 || stat.size > limit) throw new Error("Invalid file size");
    const bytes = Buffer.alloc(limit + 1);
    let length = 0;
    while (length < bytes.length) {
      const count = fs.readSync(fd, bytes, length, bytes.length - length, null);
      if (count === 0) break;
      length += count;
    }
    if (length === 0 || length > limit) throw new Error("Invalid file size");
    return bytes.subarray(0, length);
  } finally {
    fs.closeSync(fd);
  }
}

module.exports = { readRegular };
