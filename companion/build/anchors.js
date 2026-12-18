"use strict";

const acorn = require("acorn");
const walk = require("acorn-walk");
const parse5 = require("parse5");

function check(ok, label) {
  if (!ok) throw new Error(label);
}

function one(nodes, label) {
  check(nodes.length === 1, label + ": expected 1, got " + nodes.length);
  return nodes[0];
}

function parse(source) {
  return acorn.parse(source, { ecmaVersion: "latest", allowReturnOutsideFunction: true });
}

function find(tree, type, match) {
  const result = [];
  walk.simple(tree, { [type](node) { if (match(node)) result.push(node); } });
  return result;
}

function name(node) {
  if (node?.type === "Identifier") return node.name;
  if (node?.type === "MemberExpression" && !node.computed && !node.optional) {
    return name(node.object) + "." + node.property.name;
  }
}

function call(node, target, count) {
  return node?.type === "CallExpression" && !node.optional && name(node.callee) === target
    && node.arguments.length === count;
}

function constStatement(tree, id) {
  return one(tree.body.filter(n => n.type === "VariableDeclaration" && n.kind === "const"
    && n.declarations.length === 1 && name(n.declarations[0].id) === id), id);
}

function declaration(tree, id) {
  return constStatement(tree, id).declarations[0].init;
}

function block(fn, label, args, async = false) {
  check(fn?.type === "ArrowFunctionExpression" && fn.async === async && fn.body.type === "BlockStatement"
    && fn.params.length === args.length && fn.params.every((param, i) => name(param) === args[i]),
    label + ": callback signature changed");
  return fn.body;
}

function hook(tree, owner, key, args) {
  const prop = one(find(tree, "Property", p => name(p.key) === key || p.key.value === key), key);
  check(owner.type === "ObjectExpression" && owner.properties.includes(prop)
    && !prop.computed && prop.kind === "init", key + ": wrong owner");
  return block(prop.value, key, args);
}

function statementCall(body, target, count) {
  return one(body.body.filter(s => call(s.expression, target, count)), target).expression;
}

function insert(source, edits) {
  for (const [offset, text] of edits.sort((a, b) => b[0] - a[0])) {
    source = source.slice(0, offset) + text + source.slice(offset);
  }
  parse(source);
  return source;
}

function main(source, host) {
  const tree = parse(source);
  check(!find(tree, "CallExpression", n => call(n, "require", 1)
    && ["./companion/main", "./companion/main.js"].includes(n.arguments[0].value)).length,
    "main host already installed");
  const permissionStatement = constStatement(tree, "_permCtx");
  const permissions = permissionStatement.declarations[0].init;
  const permissionInit = declaration(tree, "_perm");
  check(call(permissionInit, "initPermission", 1) && name(permissionInit.arguments[0]) === "_permCtx",
    "permission context disconnected");
  const clients = hook(tree, permissions, "getRemoteApprovalClients", []);
  const result = one(clients.body.filter(s => s.type === "ReturnStatement"), "approval return").argument;
  check(result?.type === "ConditionalExpression" && result.consequent.type === "ArrayExpression"
    && result.alternate.type === "ArrayExpression" && !result.alternate.elements.length,
    "approval fallback changed");

  const state = declaration(tree, "_stateCtx");
  const stateInit = declaration(tree, "_state");
  check(stateInit.type === "CallExpression" && call(stateInit.callee, "require", 1)
    && stateInit.callee.arguments[0].value === "./state" && stateInit.arguments.length === 1
    && name(stateInit.arguments[0]) === "_stateCtx", "state context disconnected");
  const snapshot = hook(tree, state, "broadcastSessionSnapshot", ["snapshot"]);
  const dash = statementCall(snapshot, "broadcastDashboardSessionSnapshot", 1);
  const hud = statementCall(snapshot, "broadcastSessionHudSnapshot", 1);
  check(name(dash.arguments[0]) === "snapshot" && name(hud.arguments[0]) === "snapshot"
    && dash.start < hud.start, "session broadcast order changed");
  const projection = one(tree.body.map(s => s.expression).filter(n => n?.operator === "="
    && name(n.left) === "displayedVisualProjection" && call(n.right, "createDisplayedVisualProjection", 1)),
    "displayedVisualProjection");
  const visual = hook(tree, projection.right.arguments[0], "onCommit", ["visual"]);
  check(call(visual.body[0]?.expression, "syncDisplayedVisualGeometry", 0), "visual commit order changed");

  const lock = declaration(tree, "gotTheLock");
  const gate = one(tree.body.filter(s => s.type === "IfStatement" && s.test.operator === "!"
    && name(s.test.argument) === "gotTheLock"), "single instance");
  check(call(lock, "app.requestSingleInstanceLock", 0) && gate.alternate?.type === "BlockStatement"
    && permissions.start < permissionInit.start && permissionInit.start < state.start
    && state.start < stateInit.start && stateInit.start < projection.start && projection.start < lock.start
    && lock.start < gate.start, "main initialization order changed");
  const then = one(find(tree, "CallExpression", n => n.callee.property?.name === "then"
    && call(n.callee.object, "app.whenReady", 0)), "app.whenReady().then");
  const quit = one(gate.alternate.body.map(s => s.expression).filter(n => call(n, "app.on", 2)
    && n.arguments[0].value === "before-quit"), "before-quit");
  check(gate.alternate.body.some(s => s.expression === then) && then.start < quit.start
    && then.arguments.length === 1 && !then.callee.computed && !then.optional, "ready scope or order changed");
  const ready = block(then.arguments[0], "ready", [], true);
  const exit = block(quit.arguments[1], "before-quit", ["event"]);
  statementCall(ready, "createWindow", 0);
  check(exit.body.some(s => name(s.expression?.left) === "isQuitting" && s.expression.right.value === true),
    "quit state changed");

  const dndHooks = [];
  if (host) {
    check(name(declaration(tree, "sessions")) === "_state.sessions", "runtime sessions changed");
    check(name(declaration(tree, "pendingPermissions")) === "_perm.pendingPermissions", "permission registry changed");
    one(tree.body.filter(n => n.type === "VariableDeclaration" && n.kind === "let"
      && n.declarations.some(d => name(d.id) === "doNotDisturb" && d.init?.value === false)), "permission DND binding");
    const dndSetters = find(tree, "Property", p => p.kind === "set" && !p.computed && name(p.key) === "doNotDisturb");
    check(dndSetters.length === 2, "permission DND setters changed");
    for (const setter of dndSetters) {
      const fn = setter.value;
      const statement = fn.body.body[0];
      const assignment = statement.expression;
      check(fn.params.length === 1 && name(fn.params[0]) === "v" && assignment?.type === "AssignmentExpression"
        && assignment.operator === "=" && name(assignment.left) === "doNotDisturb" && name(assignment.right) === "v",
      "permission DND setter changed");
      dndHooks.push([statement.end, " if (doNotDisturb) __clawdHost?.suspendDecisions();"]);
    }
    const live = one(tree.body.flatMap(n => n.declarations || []).filter(d => name(d.init) === "_perm"
      && d.id.type === "ObjectPattern" && d.id.properties.some(p => name(p.key) === "isPermissionEntryLive"
        && name(p.value) === "isPermissionEntryLive" && !p.computed)), "permission liveness binding");
    check(live.start < gate.start, "permission liveness order changed");
    one(tree.body.filter(n => n.type === "FunctionDeclaration" && name(n.id) === "getSettingsWindow"
      && !n.params.length && call(n.body.body[0]?.argument, "settingsWindowRuntime.getWindow", 0)), "settings window");
    const binding = one(tree.body.flatMap(n => n.declarations || []).filter(d =>
      call(d.init, "require", 1) && d.init.arguments[0].value === "electron"
      && d.id.properties?.some(p => name(p.key) === "ipcMain" && name(p.value) === "ipcMain")), "ipcMain");
    check(binding.start < gate.start, "ipcMain order");
  }
  const load = host ? [
    "let __clawdHost;",
    'try { __clawdHost = require("./companion/main"); }',
    'catch { console.warn("Companion plugin host could not load"); }',
    "",
  ].join("\n") : 'const __clawdHost = require("./companion/main");\n';
  return insert(source, [
    [permissionStatement.start, load],
    [ready.start + 1, host ? "\n    if (__clawdHost) __clawdHost.start({ ipcMain, getSettingsWindow, readSessions: () => _state.buildSessionSnapshot(), readRuntime: id => sessions.get(id), pending: () => pendingPermissions, isPermissionEntryLive: entry => !doNotDisturb && isPermissionEntryLive(entry) });" : "\n    __clawdHost.start(() => _state.buildSessionSnapshot());"],
    [exit.start + 1, host ? "\n    __clawdHost?.stop();" : "\n    __clawdHost.stop();"],
    ...(host ? [[result.start, "("], [result.end, ").concat(__clawdHost?.approvalClients() ?? [])"], ...dndHooks] : [[snapshot.start + 1, "\n    __clawdHost.snapshot(snapshot);"],
    [visual.start + 1, "\n    __clawdHost.visual(visual);"],
    [result.start, "("], [result.end, ").concat(__clawdHost.clients())"]]),
  ]);
}

function preload(source, bundle) {
  const tree = parse(source);
  check(!find(tree, "CallExpression", n => call(n, "contextBridge.exposeInMainWorld", 2)
    && ["companionProbe", "companionPlugins"].includes(n.arguments[0].value)).length, "companionProbe already installed");
  const bindings = one(tree.body.flatMap(s => s.declarations || []).filter(d =>
    call(d.init, "require", 1) && d.init.arguments[0].value === "electron"), "electron bindings");
  for (const id of ["contextBridge", "ipcRenderer"]) {
    check(bindings.id.properties?.some(p => name(p.key) === id && name(p.value) === id), id);
  }
  const exposed = one(find(tree, "CallExpression", n => call(n, "contextBridge.exposeInMainWorld", 2)
    && n.arguments[0].value === "settingsAPI"), "settingsAPI");
  check(tree.body.some(s => s.expression === exposed) && bindings.start < exposed.start
    && exposed.arguments[1].type === "ObjectExpression", "settings bridge scope");
  // Sandboxed Electron preloads cannot require arbitrary local modules.
  return insert(source, [[source.length, "\n;" + bundle]]);
}

function renderer(source, host) {
  const tree = parse(source);
  check(!find(tree, "MemberExpression", n => name(n) === "globalThis.CompanionProbe"
    || name(n) === "window.CompanionProbe" || name(n) === "globalThis.CompanionSettings").length, "renderer host already installed");
  const core = declaration(tree, "core");
  const tabs = declaration(tree, "SIDEBAR_TABS");
  const render = statementCall(tree, "core.ops.installRenderHooks", 1);
  const about = statementCall(tree, "globalThis.ClawdSettingsTabAbout.init", 1);
  const bootstrap = one(find(tree, "CallExpression", n => call(n, "core.ops.applyBootstrap", 1)), "bootstrap");
  check(name(core) === "globalThis.ClawdSettingsCore" && tabs.type === "ArrayExpression"
    && name(about.arguments[0]) === "core" && core.start < tabs.start && tabs.start < render.start
    && render.start < about.start && about.start < bootstrap.start, "settings renderer order changed");
  return insert(source, [[about.end, host ? ';\ntry { globalThis.CompanionSettings.init(core, SIDEBAR_TABS); } catch { console.warn("Companion settings unavailable"); }' : ";\nglobalThis.CompanionProbe.init(core)"]]);
}

function html(source) {
  const scripts = [];
  function visit(node) {
    if (node.tagName === "script") scripts.push(node);
    node.childNodes?.forEach(visit);
  }
  visit(parse5.parse(source, { sourceCodeLocationInfo: true }));
  check(!scripts.some(s => s.attrs.some(a => a.name === "src"
    && /^(?:\.\/)?companion\/renderer\.js(?:[?#]|$)/.test(a.value))), "duplicate companion renderer");
  function script(src) {
    const node = one(scripts.filter(s => s.attrs.some(a => a.name === "src" && a.value === src)), src);
    check(node.attrs.length === 1 && node.sourceCodeLocation.endTag, src + ": script attributes changed");
    return node.sourceCodeLocation.startOffset;
  }
  const offset = script("settings-renderer.js");
  check(script("settings-ui-core.js") < offset, "settings script order changed");
  return source.slice(0, offset) + '<script src="companion/renderer.js"></script>\n' + source.slice(offset);
}

module.exports = { main, preload, renderer, html };
