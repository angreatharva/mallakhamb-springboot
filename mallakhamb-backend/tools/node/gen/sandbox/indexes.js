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
// Startup step 3 (scripts/startup.js) registers the migration log's model before step 4 reconciles indexes, so a real
// start builds its index too. initialize() only defines the model; it does not touch the database.
const MigrationRunner = require(path.join(SERVER, 'src', 'infrastructure', 'database', 'migration-runner.js'));
const quiet = { info() {}, warn() {}, error() {}, debug() {} };
new MigrationRunner(quiet).initialize();
// The migration files Node knows (MigrationRunner.getMigrationFiles: .js, not the template, sorted).
const migrations = fs.readdirSync(path.join(SERVER, 'src', 'migrations')).filter((f) => f.endsWith('.js') && !f.includes('template')).sort();

global.sandboxEmit({
  migrations,
  models: mongoose.modelNames().map((name) => {
    const model = mongoose.model(name);
    return {
      model: name,
      collection: model.collection.collectionName,
      indexes: model.schema.indexes().map(([key, options = {}]) => ({ key: Object.entries(key), options })),
    };
  }),
});
