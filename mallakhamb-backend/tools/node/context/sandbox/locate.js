'use strict';
/**
 * Runs inside the sandbox (lib/sandbox.js): finds where Node's functions live, for context-pack (07 §2).
 *
 * - every route's handler (the last function on the route; asyncHandler's inner function when it wraps one);
 * - every method of every Service and Repository the DI container registers (the names the call tracer records).
 *
 * V8 reports where each function starts (an in-process inspector session, `[[FunctionLocation]]`; a bound
 * function is followed to its target). Emits
 *   { handlers: [{ method, path, file, at }], members: { '<name>.<method>': { file, at } },
 *     fields: { '<name>': { '<field>': '<container name>' } }, unresolved: [...] }
 * with `at` a character offset into the file; context-pack cuts the function out with Babel.
 */
const fs = require('node:fs');
const path = require('node:path');

const SERVER = process.cwd();
const SRC = path.join(SERVER, 'src');
const rel = (f) => path.relative(SERVER, f).split(path.sep).join('/');

// asyncHandler hides the controller function in a closure: keep a reference on the wrapper.
{
  const file = require.resolve(path.join(SRC, 'middleware', 'error.middleware.js'));
  const mod = require(file);
  const original = mod.asyncHandler;
  mod.asyncHandler = function asyncHandler(fn) {
    const wrapper = original(fn);
    Object.defineProperty(wrapper, '__inner', { value: fn });
    return wrapper;
  };
}

const files = [];
(function collect(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) collect(p);
    else if (e.name.endsWith('.js')) files.push({ file: rel(p), text: fs.readFileSync(p, 'utf8') });
  }
})(SRC);

const unresolved = [];
// V8 knows where every function starts: ask it through an in-process inspector session (no network involved).
const inspector = require('node:inspector');
const session = new inspector.Session();
session.connect();
const scripts = new Map();
session.on('Debugger.scriptParsed', ({ params }) => scripts.set(params.scriptId, params.url));
const post = (method, params) => {
  let out;
  let failure;
  session.post(method, params, (error, result) => {
    failure = error;
    out = result;
  });
  if (failure) throw failure;
  return out;
};
post('Debugger.enable');
const lineStarts = new Map();
function offsetOf(file, line, column) {
  if (!lineStarts.has(file)) {
    const text = files.find((f) => f.file === file).text;
    const starts = [0];
    for (let i = text.indexOf('\n'); i >= 0; i = text.indexOf('\n', i + 1)) starts.push(i + 1);
    lineStarts.set(file, starts);
  }
  return lineStarts.get(file)[line] + column;
}
/** { file, at } for a function (a bound function: its target), `at` being V8's start offset in the file. */
function locate(fn, what) {
  globalThis.__twinrunProbe = fn;
  try {
    for (let depth = 0; depth < 4; depth++) {
      const { result } = post('Runtime.evaluate', { expression: 'globalThis.__twinrunProbe' });
      const { internalProperties = [] } = post('Runtime.getProperties', { objectId: result.objectId, ownProperties: true });
      const target = internalProperties.find((p) => p.name === '[[TargetFunction]]');
      if (target) {
        post('Runtime.callFunctionOn', { objectId: target.value.objectId, functionDeclaration: 'function () { globalThis.__twinrunProbe = this; }' });
        continue;
      }
      const loc = internalProperties.find((p) => p.name === '[[FunctionLocation]]')?.value?.value;
      const url = loc && scripts.get(loc.scriptId);
      const abs = url && (url.startsWith('file:') ? require('node:url').fileURLToPath(url) : url);
      if (!abs || !abs.startsWith(SRC)) break;
      const file = rel(abs);
      return { file, at: offsetOf(file, loc.lineNumber, loc.columnNumber) };
    }
  } finally {
    delete globalThis.__twinrunProbe;
  }
  if (what) unresolved.push({ what });
  return null;
}

function mountPathOf(regexp) {
  if (!regexp) return '';
  const source = regexp.source;
  if (source === '^\\/?$' || source === '^\\/?(?=\\/|$)') return '';
  return source
    .replace(/^\^/, '')
    .replace(/\\\/\?\(\?=\\\/\|\$\)$/, '')
    .replace(/\$$/, '')
    .replace(/\\\//g, '/')
    .replace(/\(\?:\(\[\^\\?\/]\+\?\)\)/g, ':param');
}

/** A variable `name` captured by a function's closure, read from V8's [[Scopes]] (objects and functions too). */
function closureValue(fn, name) {
  globalThis.__twinrunProbe = fn;
  try {
    const { result } = post('Runtime.evaluate', { expression: 'globalThis.__twinrunProbe' });
    const { internalProperties = [] } = post('Runtime.getProperties', { objectId: result.objectId, ownProperties: true });
    const scopes = internalProperties.find((p) => p.name === '[[Scopes]]');
    if (!scopes) return undefined;
    for (const scope of post('Runtime.getProperties', { objectId: scopes.value.objectId, ownProperties: true }).result) {
      if (!scope.value?.objectId) continue;
      const hit = post('Runtime.getProperties', { objectId: scope.value.objectId, ownProperties: true }).result.find((v) => v.name === name);
      if (!hit) continue;
      if (!hit.value?.objectId) return hit.value?.value;
      post('Runtime.callFunctionOn', { objectId: hit.value.objectId, functionDeclaration: 'function () { globalThis.__twinrunOut = this; }' });
      const out = globalThis.__twinrunOut;
      delete globalThis.__twinrunOut;
      return out;
    }
    return undefined;
  } finally {
    delete globalThis.__twinrunProbe;
  }
}

/**
 * The function a thin route handler forwards to, so the pack shows the controller and not the forwarder:
 * - `(req, res, next) => container.resolve('xController').coach[name](req, res, next)` (`name` from the closure);
 * - `(req, res, next) => container.resolve('xController').method(req, res, next)`;
 * - `(req, res, next) => Promise.resolve(fn(req, res, next)).catch(next)` (a router's own asyncHandler);
 * - `(req, res) => healthController.liveness(req, res)`.
 */
const RESOLVED = /container\.resolve\(\s*'(\w+)'\s*\)((?:\.\w+)*?)(?:\.(\w+)|\[(\w+)\])\s*\(\s*req\b/;
const WRAPPED_FN = /Promise\.resolve\(\s*(\w+)\(\s*req\b/;
const VIA_OBJECT = /^(?:async\s*)?\([^)]*\)\s*=>\s*(\w+)\.(\w+)\(\s*req\b/;
function forwardTarget(fn) {
  const text = String(fn);
  let out = null;
  let m = RESOLVED.exec(text);
  if (m) {
    let target = container.resolve(m[1]);
    for (const prop of m[2].split('.').filter(Boolean)) target = target?.[prop];
    const key = m[3] ?? closureValue(fn, m[4]);
    out = typeof key === 'string' ? target?.[key] : null;
  } else if ((m = WRAPPED_FN.exec(text))) out = closureValue(fn, m[1]);
  else if ((m = VIA_OBJECT.exec(text))) out = closureValue(fn, m[1])?.[m[2]];
  return typeof out === 'function' ? (out.__inner ?? out) : null;
}

const handlers = [];
function walk(stack, prefix) {
  for (const layer of stack) {
    if (layer.route) {
      const last = layer.route.stack[layer.route.stack.length - 1]?.handle;
      const direct = last?.__inner ?? last;
      const fn = (direct && forwardTarget(direct)) || direct;
      for (const method of Object.keys(layer.route.methods).filter((m) => m !== '_all')) {
        // A route whose last function is not Node's own (a rate limiter mounted ahead of the real route): kept
        // only if no later route with the same method and path has a handler in src/.
        const where = fn ? locate(fn, null) : null;
        handlers.push({ method: method.toUpperCase(), path: (prefix + layer.route.path).replace(/\/{2,}/g, '/'), ...where });
      }
    } else if (layer.handle?.stack) {
      walk(layer.handle.stack, prefix + mountPathOf(layer.regexp));
    }
  }
}

const { bootstrap } = require(path.join(SRC, 'infrastructure', 'bootstrap'));
const { createApp } = require(path.join(SRC, 'infrastructure', 'createApp'));
const { container } = bootstrap();
walk(createApp(container)._router.stack, '');

const members = {};
const instances = new Map();
for (const name of [...container.services.keys()].filter((n) => /(Service|Repository)$/.test(n)).sort()) {
  try {
    instances.set(name, container.resolve(name));
  } catch (error) {
    unresolved.push({ what: name, error: error.message });
  }
}
const nameOf = new Map([...instances].map(([n, i]) => [i, n]));
// Dependencies a service keeps under its own field names (this.scoring = scoringService), for static slices.
const fields = {};
for (const [name, instance] of instances) {
  const own = Object.entries(instance).filter(([, v]) => v && typeof v === 'object' && nameOf.has(v));
  // ...and lazy getters (`get scoring() { return container.resolve('scoringService') }`).
  for (let p = Object.getPrototypeOf(instance); p && p !== Object.prototype; p = Object.getPrototypeOf(p)) {
    for (const [k, d] of Object.entries(Object.getOwnPropertyDescriptors(p))) {
      if (!d.get) continue;
      try {
        const v = instance[k];
        if (v && typeof v === 'object' && nameOf.has(v)) own.push([k, v]);
      } catch {
        /* a getter that needs request state */
      }
    }
  }
  if (own.length) fields[name] = Object.fromEntries(own.map(([k, v]) => [k, nameOf.get(v)]));
}
for (const [name, instance] of instances) {
  const seen = new Set();
  // Class methods down the prototype chain (what the tracer wraps), then function-valued own properties of a
  // factory-made object.
  for (let p = Object.getPrototypeOf(instance); p && p !== Object.prototype; p = Object.getPrototypeOf(p)) {
    for (const m of Object.getOwnPropertyNames(p)) {
      if (m === 'constructor' || seen.has(m)) continue;
      const d = Object.getOwnPropertyDescriptor(p, m);
      if (typeof d.value !== 'function') continue;
      seen.add(m);
      const where = locate(d.value, `${name}.${m}`);
      if (where) members[`${name}.${m}`] = where;
    }
  }
  if (Object.getPrototypeOf(instance) === Object.prototype) {
    for (const [m, v] of Object.entries(instance)) {
      if (typeof v !== 'function' || seen.has(m)) continue;
      const where = locate(v, `${name}.${m}`);
      if (where) members[`${name}.${m}`] = where;
    }
  }
}

const byRoute = new Map();
for (const h of handlers) {
  const key = `${h.method} ${h.path}`;
  if (!byRoute.has(key) || (!byRoute.get(key).file && h.file)) byRoute.set(key, h);
}
for (const [key, h] of byRoute) if (!h.file) unresolved.push({ what: key });
global.sandboxEmit({ handlers: [...byRoute.values()], members, fields, unresolved });
