'use strict';
/**
 * Runs inside the sandbox (lib/sandbox.js): every Mongoose model Node registers, described as MongooseCompat needs
 * it to write documents as Mongoose writes them: collection, timestamps, version key, and the schema's paths in the
 * order Mongoose builds a document (definition order, nested objects and sub-schemas kept as trees), each with its
 * type, default (a value, or the default function's name/source), enum and string casts (lowercase, trim, uppercase).
 */
const path = require('node:path');
const fs = require('node:fs');

const SERVER = process.cwd();
const mongoose = require(require.resolve('mongoose', { paths: [SERVER] }));
require(path.join(SERVER, 'src', 'infrastructure', 'bootstrap')).bootstrap();
const dir = path.join(SERVER, 'src', 'models');
for (const f of fs.readdirSync(dir).filter((x) => x.endsWith('.js')).sort()) require(path.join(dir, f));
new (require(path.join(SERVER, 'src', 'infrastructure', 'database', 'migration-runner.js')))({ info() {}, warn() {}, error() {}, debug() {} }).initialize();

function defaultOf(st) {
  const d = st.defaultValue;
  if (d === undefined) return undefined;
  if (typeof d === 'function') {
    const src = String(d);
    return { fn: d === Date.now ? 'Date.now' : d.name && /^[A-Za-z_$][\w$]*$/.test(d.name) ? d.name : src.replace(/\s+/g, ' ').slice(0, 200) };
  }
  if (d instanceof Date) return { value: { $date: d.toISOString() } };
  if (d instanceof mongoose.Types.ObjectId) return { value: { $oid: d.toHexString() } };
  return { value: d };
}

function describePath(name, st) {
  const o = st.options || {};
  const out = { path: name, instance: st.instance };
  const d = defaultOf(st);
  if (d !== undefined) out.default = d;
  if (Array.isArray(o.enum) && o.enum.length) out.enum = o.enum;
  else if (o.enum && Array.isArray(o.enum.values)) out.enum = o.enum.values;
  for (const k of ['lowercase', 'uppercase', 'trim', 'required', 'unique']) if (o[k] === true) out[k] = true;
  if (o.select === false) out.select = false;
  if (typeof o.ref === 'string') out.ref = o.ref; // the model a populate reads
  // Mongoose's validators for the path, in the order it runs them (required first), as MongooseCompat runs them;
  // a function's source is kept so Java's hand ports can be held to it.
  const src = (f) => String(f).replace(/\s+/g, ' ');
  const validators = (st.validators || []).map((v) => {
    const d = { type: v.type };
    if (typeof v.message === 'string') d.message = v.message;
    for (const k of ['minlength', 'maxlength', 'min', 'max']) if (v[k] !== undefined) d.value = v[k] instanceof Date ? v[k].toISOString() : v[k];
    if (v.regexp) d.regexp = { source: v.regexp.source, flags: v.regexp.flags };
    if (v.type === 'user defined') d.fn = src(v.validator);
    if (v.type === 'required' && typeof st.originalRequiredValue === 'function') d.fn = src(st.originalRequiredValue);
    return d;
  });
  if (validators.length) out.validators = validators;
  if (st.instance === 'Array') {
    if (st.schema) out.items = { instance: 'Embedded', paths: describeSchema(st.schema) };
    else if (st.caster) out.items = describePath('$', st.caster);
  } else if (st.instance === 'Embedded' && st.schema) {
    out.paths = describeSchema(st.schema);
  }
  return out;
}

/** The schema's paths as Mongoose builds a document: nested plain objects become { nested: [...] }. */
function describeSchema(schema) {
  const root = [];
  const nodes = new Map([['', root]]);
  for (const [name, st] of Object.entries(schema.paths)) {
    const parts = name.split('.');
    let parent = root;
    for (let i = 0; i < parts.length - 1; i++) {
      const prefix = parts.slice(0, i + 1).join('.');
      if (!nodes.has(prefix)) {
        const nested = [];
        parent.push({ path: parts[i], nested });
        nodes.set(prefix, nested);
      }
      parent = nodes.get(prefix);
    }
    parent.push(describePath(parts[parts.length - 1], st));
  }
  return root;
}

global.sandboxEmit({
  models: mongoose.modelNames().map((name) => {
    const model = mongoose.model(name);
    const ts = model.schema.options.timestamps;
    return {
      model: name,
      collection: model.collection.collectionName,
      timestamps: ts ? { createdAt: ts.createdAt === undefined || ts.createdAt === true ? 'createdAt' : ts.createdAt, updatedAt: ts.updatedAt === undefined || ts.updatedAt === true ? 'updatedAt' : ts.updatedAt } : null,
      versionKey: model.schema.options.versionKey === false ? null : model.schema.options.versionKey || '__v',
      minimize: model.schema.options.minimize !== false,
      paths: describeSchema(model.schema),
    };
  }),
});
