"use strict";

// JVM test peer only. This process has no listeners, credentials or real agents.
const { createInterface } = require("node:readline");
const { createDesktop } = require("../protocol/desktop");
const computer = process.argv[2];
if (!["pc-a", "pc-b"].includes(computer)) throw new Error("Unknown fixture");
const desktop = createDesktop({ computer, device: "phone-1", now: () => 1000 });
let link = desktop.connect();
let queued;

function handle(message) {
  switch (message.type) {
    case "disconnect":
      link.close();
      link = desktop.connect();
      return { type: "disconnected" };
    case "finish":
      if (!queued || desktop.deliveries() !== 1) throw new Error("Expected one pending delivery");
      desktop.advance(queued, "running");
      desktop.advance(queued, "completed");
      queued = undefined;
      return { type: "finished" };
    default: {
      const response = link.request(message);
      if (response.status === "queued") queued = response.operationId;
      return response;
    }
  }
}

createInterface({ input: process.stdin, crlfDelay: Infinity }).on("line", line => {
  try {
    const response = handle(JSON.parse(line));
    process.stdout.write(JSON.stringify(response) + "\n");
  } catch {
    process.stdout.write('{"type":"error","code":"BAD_TEST_INPUT"}\n');
  }
});
