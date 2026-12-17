"use strict";

// No application data or generic IPC requests cross this channel.
const READY = "companion/1/ready";
const PING = "companion/1/ping";
const PONG = "companion/1/pong";

function serve(handle) {
  const port = process.parentPort;
  if (!port && !process.send) throw new Error("Missing host channel");
  const send = value => port ? port.postMessage(value) : process.send(value);
  // If the host disappears without cleanup, the plugin must not outlive it.
  const lease = setTimeout(() => process.exit(1), 60_000);
  function receive(value) {
    if (value !== PING) {
      if (!handle?.(value, send)) process.exit(1);
      return;
    }
    lease.refresh();
    send(PONG);
  }
  if (port) {
    port.on("message", event => receive(event.data));
  } else {
    // Standalone Node child for contract tests.
    process.on("disconnect", () => process.exit(0));
    process.on("message", receive);
  }
  send(READY);
}

module.exports = { serve, READY, PING, PONG };
