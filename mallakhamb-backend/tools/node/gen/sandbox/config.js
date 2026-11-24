'use strict';
/**
 * Runs inside the sandbox (lib/sandbox.js): reads Node's configuration schema from config-manager.js.
 *
 * - shape: load() with every getter returning a marker, so each leaf of the config tree names its variable and
 *   getter kind;
 * - calls: load() with the real getters (validate() skipped), logging every getter call with its default as
 *   evaluated under this process's NODE_ENV (the caller runs this twice to find NODE_ENV-dependent defaults);
 * - validations: the messages validate() can raise, with their lines.
 */
const fs = require('node:fs');
const path = require('node:path');

const file = path.join(process.cwd(), 'src', 'config', 'config-manager.js');
const manager = require(file);
const proto = Object.getPrototypeOf(manager);
const KINDS = { getString: 'string', getNumber: 'number', getBoolean: 'boolean', getArray: 'array', getRequired: 'required' };

function fresh() {
  const m = Object.create(proto);
  m.config = null;
  m.env = process.env.NODE_ENV || 'development';
  return m;
}

// Shape: markers at the leaves.
const originals = {};
for (const [fn, kind] of Object.entries(KINDS)) {
  originals[fn] = proto[fn];
  proto[fn] = function marker(key) {
    return { __env: key, __kind: kind };
  };
}
const originalValidate = proto.validate;
proto.validate = () => {};
const shapeTree = fresh().load();
const shape = [];
(function walk(node, at) {
  for (const [k, v] of Object.entries(node)) {
    const p = at ? `${at}.${k}` : k;
    if (v && typeof v === 'object' && '__env' in v) shape.push({ path: p, env: v.__env, kind: v.__kind });
    else if (v && typeof v === 'object' && !Array.isArray(v)) walk(v, p);
    else shape.push({ path: p, env: null, kind: 'computed', value: v });
  }
})(shapeTree, '');

// Calls: the real getters, logged.
const calls = [];
for (const [fn, kind] of Object.entries(KINDS)) {
  proto[fn] = function logged(key, defaultValue) {
    calls.push({ env: key, kind, default: kind === 'required' ? null : defaultValue === undefined ? null : defaultValue });
    return originals[fn].call(this, key, defaultValue);
  };
}
fresh().load();
proto.validate = originalValidate;

// Validation messages, with lines (the rules are ported by hand; this is the checklist).
const validations = [];
fs.readFileSync(file, 'utf8').split(/\r?\n/).forEach((text, i) => {
  const m = text.match(/errors\.push\((`[^`]*`|'[^']*')\)/);
  if (m) validations.push({ line: i + 1, message: m[1].slice(1, -1) });
});

global.sandboxEmit({ nodeEnv: process.env.NODE_ENV, shape, calls, validations });
