'use strict';
/**
 * gen-enums, report mode (07 §1 generator 1, 08 §16).
 *
 * Reads every Mongoose schema at runtime (no connection) and the config lists
 * they draw on, and reports each enum-like field: its allowed values (or its
 * pattern), and which config constant, if any, those values equal.
 */
const fs = require('node:fs');
const path = require('node:path');
const { SERVER, requireServer } = require('../lib/server');

const CONFIG_SOURCES = ['src/config/cop-rules', 'src/config/competition-levels', 'src/config/judge-seats'];

/** Every exported array of strings, and every exported RegExp, in the config modules, by "module.NAME". */
function configLists() {
  const lists = {};
  const patterns = {};
  for (const rel of CONFIG_SOURCES) {
    const mod = requireServer(rel);
    for (const [name, value] of Object.entries(mod)) {
      if (Array.isArray(value) && value.length && value.every((v) => typeof v === 'string')) {
        lists[`${path.basename(rel)}.${name}`] = [...value];
      } else if (value instanceof RegExp) {
        patterns[`${path.basename(rel)}.${name}`] = String(value);
      }
    }
  }
  return { lists, patterns };
}

function walk(schema, prefix, out) {
  schema.eachPath((p, type) => {
    const full = prefix ? `${prefix}.${p}` : p;
    if (type.schema) walk(type.schema, type.instance === 'Array' ? `${full}[]` : full, out);
    const target = type.caster && type.instance === 'Array' ? type.caster : type;
    const values = target.enumValues && target.enumValues.length ? [...target.enumValues] : null;
    const match = target.options && target.options.match;
    const pattern = match ? String(Array.isArray(match) ? match[0] : match) : null;
    if (values || pattern) {
      out.push({ path: type.instance === 'Array' && !type.schema ? `${full}[]` : full, values, pattern, default: target.options && typeof target.options.default !== 'function' ? target.options.default : undefined });
    }
  });
}

function enumFields() {
  const modelsDir = path.join(SERVER, 'src', 'models');
  const fields = [];
  for (const file of fs.readdirSync(modelsDir).filter((f) => f.endsWith('.js')).sort()) {
    const model = requireServer(`src/models/${file}`, { allowMongoose: true });
    const name = path.basename(file, '.js');
    const found = [];
    walk(model.schema, '', found);
    for (const f of found) fields.push({ model: name, collection: model.collection.collectionName, ...f });
  }
  return fields;
}

const sameSet = (a, b) => a.length === b.length && [...a].sort().join('\u0000') === [...b].sort().join('\u0000');

function report() {
  const { lists, patterns } = configLists();
  const fields = enumFields().map((f) => ({
    ...f,
    equals: f.values
      ? Object.keys(lists).filter((k) => sameSet(lists[k], f.values))
      : Object.keys(patterns).filter((k) => patterns[k] === f.pattern),
  }));
  return { lists, patterns, fields };
}

module.exports = { report };
