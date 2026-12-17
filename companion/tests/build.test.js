"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const { createRequire } = require("node:module");
const { createHash } = require("node:crypto");
const { execFileSync } = require("node:child_process");
const { SHA, FILES, transform, build } = require("../build");
const finalize = require("../build/finalize");

test("Windows retries only the final rename and preserves the last failure", t => {
  const waits = [];
  const transient = code => Object.assign(new Error(code), { code });
  const codes = ["EPERM", "EBUSY", "EACCES"];
  const rename = t.mock.method(fs, "renameSync", (from, to) => {
    assert.deepEqual([from, to], ["pending", "enhanced"]);
    if (codes.length) throw transient(codes.shift());
  });
  t.mock.method(fs, "lstatSync", () => undefined);
  finalize("pending", "enhanced", "win32", ms => waits.push(ms));
  assert.deepEqual(waits, [25, 50, 100]);
  assert.equal(rename.mock.callCount(), 4);
  waits.length = 0;
  const denied = transient("EPERM");
  rename.mock.mockImplementation(() => { throw denied; });
  assert.throws(() => finalize("pending", "enhanced", "win32", ms => waits.push(ms)), e => e === denied);
  assert.equal(waits.reduce((a, b) => a + b, 0), 1575);
});

test("no retry on unrelated errors, other platforms or competing output", t => {
  const stat = t.mock.method(fs, "lstatSync", () => undefined);
  let code = "EPERM";
  const rename = t.mock.method(fs, "renameSync", () => { throw Object.assign(new Error(), { code }); });
  assert.throws(() => finalize("pending", "enhanced", "linux", assert.fail), { code });
  code = "ENOENT";
  assert.throws(() => finalize("pending", "enhanced", "win32", assert.fail), { code });
  code = "EBUSY";
  assert.throws(() => finalize("pending", "enhanced", "win32", () => {
    stat.mock.mockImplementation(() => ({}));
  }), { code: "EEXIST" });
  assert.equal(rename.mock.callCount(), 3);
});
const buildRequire = createRequire(require.resolve("../build"));
const acorn = buildRequire("acorn");
const walk = buildRequire("acorn-walk");

const project = path.resolve(__dirname, "../..");
const git = (...args) => execFileSync("git", args, { cwd: project, encoding: "utf8" });
const [main, preload, renderer, html] = [
  "src/main.js", "src/preload-settings.js", "src/settings-renderer.js", "src/settings.html",
];
const sources = Object.freeze(Object.fromEntries([main, preload, renderer, html]
  .map(file => [file, git("show", SHA + ":" + file)])));

for (const [name, file, before, after] of [
  ["missing ready", main, "app.whenReady().then(async", "app.whenReady().catch(async"],
  ["duplicate ready", main, "app.whenReady().then(async", "app.whenReady().then(async () => {}); app.whenReady().then(async"],
  ["wrong snapshot parameter", main, "broadcastSessionSnapshot: (snapshot)", "broadcastSessionSnapshot: (latest)"],
  ["wrong snapshot owner", main, "const _stateCtx =", "const unrelatedCtx ="],
  ["disconnected snapshot context", main, 'require("./state")(_stateCtx)', 'require("./state")({})'],
  ["disconnected approval context", main, "initPermission(_permCtx)", "initPermission({})"],
  ["reordered snapshot fanout", main,
    "broadcastDashboardSessionSnapshot(snapshot);\n    broadcastSessionHudSnapshot(snapshot);",
    "broadcastSessionHudSnapshot(snapshot);\n    broadcastDashboardSessionSnapshot(snapshot);"],
  ["changed approval fallback", main, '? [{ name: "feishu", client }]\n      : [];', "? [client] : [null];"],
  ["renamed visual hook", main, "onCommit: (visual)", "onDisplay: (visual)"],
  ["missing approvals", main, "getRemoteApprovalClients: ()", "otherClients: ()"],
  ["missing quit", main, 'app.on("before-quit", (event)', 'app.on("will-quit", (event)'],
  ["renamed bridge", preload, 'exposeInMainWorld("settingsAPI"', 'exposeInMainWorld("otherAPI"'],
  ["bridge collision", preload, '"use strict";', '$&\ncontextBridge.exposeInMainWorld("companionProbe", {});'],
  ["missing sidebar", renderer, "const SIDEBAR_TABS =", "const OTHER_TABS ="],
  ["duplicate renderer", html, '<script src="settings-renderer.js"></script>', "$&$&"],
  ["duplicate probe script", html, '<script src="settings-renderer.js"></script>',
    '<script src="companion/renderer.js"></script>\n$&'],
]) {
  test("reject " + name, () => {
    const altered = sources[file].replace(before, after);
    assert.notEqual(altered, sources[file], "stale mutation for " + name);
    assert.throws(() => transform({ ...sources, [file]: altered }), error => {
      assert.ok(error.message.includes(SHA) && error.message.includes(file), error.message);
      return true;
    });
  });
}

// Compare every extracted byte to the corresponding Git blob, independently
// of the builder's own change list. Also catch missing assets or extra files.
function inventory(root) {
  const original = new Map(git("ls-tree", "-rz", SHA).split("\0").filter(Boolean).map(line => {
    const [header, file] = line.split("\t");
    return [file, header.split(" ")[2]];
  }));
  const changed = [], added = [];
  for (const file of fs.readdirSync(root, { recursive: true })) {
    const absolute = path.join(root, file);
    if (fs.lstatSync(absolute).isDirectory()) continue;
    const relative = file.split(path.sep).join("/");
    const bytes = fs.readFileSync(absolute);
    const hash = createHash("sha1").update("blob " + bytes.length + "\0").update(bytes).digest("hex");
    if (!original.has(relative)) added.push(relative);
    else if (original.get(relative) !== hash) changed.push(relative);
    original.delete(relative);
  }
  assert.deepEqual([...original.keys()], [], "missing upstream files");
  return { changed: changed.sort(), added: added.sort() };
}

test("transform all four inputs from each of the 35 historical upstream trees", () => {
  const commits = git("log", "--first-parent", "--since=2026-11-16T00:00:00+08:00",
    "--format=%H", SHA, "--", main).trim().split("\n");
  assert.equal(commits.length, 35, "check that the upstream history is complete");
  // Use a single Git process. Read byte lengths before UTF-8 decoding.
  const batch = execFileSync("git", ["cat-file", "--batch"], {
    cwd: project, maxBuffer: 64 * 1024 * 1024,
    input: commits.flatMap(commit => FILES.map(file => commit + ":" + file + "\n")).join(""),
  });
  let offset = 0;
  const failures = [];
  for (const commit of commits) {
    const inputs = {};
    for (const file of FILES) {
      const end = batch.indexOf(10, offset);
      const header = batch.toString("utf8", offset, end);
      assert.match(header, / blob \d+$/);
      offset = end + 1;
      const size = Number(header.split(" ")[2]);
      inputs[file] = batch.toString("utf8", offset, offset + size);
      offset += size + 1;
    }
    try {
      const output = transform(inputs, commit);
      for (const file of FILES) assert.notEqual(output[file], inputs[file], file);
    } catch (error) {
      failures.push(commit + " " + error.message);
    }
  }
  assert.deepEqual(failures, []);
});

// Run the exact generated statements in their own VM without starting Electron,
// installing hooks or touching the user's settings.
async function exerciseMain(root, code) {
  const load = createRequire(path.join(root, main));
  const probe = load("./companion/main");
  const boundary = new Error("stop before the first upstream side effect");
  const stopHere = () => { throw boundary; };
  const noop = () => {};
  let reads = 0;
  const context = vm.createContext({
    require(id) {
      if (id === "./linux-x11-cursor") stopHere();
      assert.equal(id, "./companion/main");
      return load(id);
    },
    _state: { buildSessionSnapshot() { reads++; return []; } },
    quotaNotificationIpc: { dispose: stopHere },
    companionPets: null, quotaAlertsRuntime: null, telegramCompanion: null,
    discordPresenceBridge: null, _lanWss: null, lastDiscordPresenceVisual: null,
    reconcilePowerSaveBlocker: noop, broadcastDashboardSessionSnapshot: noop,
    broadcastSessionHudSnapshot: noop, broadcastQuotaRingProviders: noop,
    repositionFloatingBubbles: noop, syncDisplayedVisualGeometry: noop,
    repositionAnchoredFloatingSurfaces: noop, getFeishuApprovalClient: () => null,
  });
  const callbacks = {};
  const save = (name, callback) => {
    assert.ok(!callbacks[name], "duplicate " + name);
    callbacks[name] = vm.runInContext("(" + code.slice(callback.start, callback.end) + ")", context);
  };
  walk.simple(acorn.parse(code, { ecmaVersion: "latest", allowReturnOutsideFunction: true }), {
    VariableDeclaration(node) {
      if (node.declarations.some(d => d.id.name === "__clawdHost")) {
        vm.runInContext(code.slice(node.start, node.end), context);
      }
    },
    Property(node) {
      if (["broadcastSessionSnapshot", "onCommit", "getRemoteApprovalClients"].includes(node.key.name)) {
        save(node.key.name, node.value);
      }
    },
    CallExpression({ callee, arguments: args }) {
      if (callee.property?.name === "then" && callee.object?.callee?.property?.name === "whenReady") {
        save("ready", args[0]);
      }
      if (callee.object?.name === "app" && args[0]?.value === "before-quit" && args[1]?.params?.length) {
        save("quit", args[1]);
      }
    },
  });
  await assert.rejects(callbacks.ready(), error => error === boundary);
  assert.equal(reads, 1);
  callbacks.broadcastSessionSnapshot({ sessions: [] });
  callbacks.onCommit({ displayState: "idle" });
  assert.deepEqual([...callbacks.getRemoteApprovalClients()], []);
  assert.throws(callbacks.quit, error => error === boundary);
  assert.throws(callbacks.quit, error => error === boundary);
  assert.deepEqual(probe.events, ["start", "snapshot", "visual", "clients", "stop"]);
}

function exerciseSettings(read) {
  const exposed = {};
  vm.runInNewContext(read(preload), {
    process: { argv: [], platform: "win32" },
    require(name) {
      assert.equal(name, "electron", "sandboxed preload must not require local files");
      return {
        contextBridge: { exposeInMainWorld(key, api) { exposed[key] = api; } },
        ipcRenderer: { on() {} },
      };
    },
  });
  assert.ok(exposed.settingsAPI);
  assert.equal(exposed.companionProbe.loaded, true);

  const page = vm.createContext({
    window: { companionProbe: exposed.companionProbe },
    ClawdSettingsCore: { ops: { installRenderHooks() {}, restoreNavigationState() {} } },
  });
  const code = read(renderer);
  for (const [, name] of code.matchAll(/globalThis\.(ClawdSettingsTab\w+)\.init/g)) {
    page[name] = { init() {} };
  }
  const scripts = [...read(html).matchAll(/<script src="([^"]+)"/g)].map(match => match[1]);
  const entries = scripts.filter(script => ["companion/renderer.js", "settings-renderer.js"].includes(script));
  assert.deepEqual(entries, ["companion/renderer.js", "settings-renderer.js"]);
  for (const script of entries) vm.runInContext(read("src/" + script), page);
  assert.equal(page.CompanionProbe.loaded, true);
}

test("clean upstream and enhanced copies differ only at the three probe entry points", async t => {
  const { root, sha, changed, added } = await build();
  const output = path.dirname(root);
  assert.equal(path.dirname(output), path.join(project, "companion/build/.work"));
  t.after(() => fs.rmSync(output, { recursive: true, force: true, maxRetries: 3 }));
  assert.equal(sha, SHA);
  const allowed = {
    changed: [main, preload, renderer, html].sort(),
    added: ["src/companion/main.js", "src/companion/renderer.js"],
  };
  assert.deepEqual(inventory(path.join(output, "original")), { changed: [], added: [] });
  assert.deepEqual(inventory(root), allowed);
  assert.deepEqual({ changed: [...changed].sort(), added: [...added].sort() }, allowed);
  const read = file => fs.readFileSync(path.join(root, file), "utf8");
  await exerciseMain(root, read(main));
  exerciseSettings(read);
});
