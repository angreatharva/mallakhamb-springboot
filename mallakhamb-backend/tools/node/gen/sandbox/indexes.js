'use strict';
/**
 * Runs inside the sandbox (lib/sandbox.js): every Mongoose model Node registers, with its collection and the indexes
 * its schema declares (`schema.indexes()`: `schema.index(...)` and path-level `unique`/`index`), in declaration order;
 * models in Mongoose's registration order after Node's bootstrap.
 * Key order is kept as [field, direction] pairs; options as Mongoose would pass them to createIndex.
 */
const path = require('node:path');
const fs = require('node:fs');

const SERVER = process.cwd();
const mongoose = require(require.resolve('mongoose', { paths: [SERVER] }));
// Registration order is the order reconcileAll walks (and reports) in: take it from Node's own bootstrap, as a real
// start loads the models, then add any model file nothing required.
require(path.join(SERVER, 'src', 'infrastructure', 'bootstrap')).bootstrap();
const dir = path.join(SERVER, 'src', 'models');
for (const f of fs.readdirSync(dir).filter((x) => x.endsWith('.js')).sort()) require(path.join(dir, f));

global.sandboxEmit(
  mongoose.modelNames().map((name) => {
    const model = mongoose.model(name);
    return {
      model: name,
      collection: model.collection.collectionName,
      indexes: model.schema.indexes().map(([key, options = {}]) => ({ key: Object.entries(key), options })),
    };
  }),
);
