#!/usr/bin/env node
'use strict';
/**
 * What Node's index reconciliation leaves in a fresh database (`npm start` runs it: scripts/startup.js step 4), as
 * the oracle for Java's IndexReconciler: contract/indexes.json, every collection's listIndexes output, plus Node's
 * report lines. Runs Node's own index-manager.js on a private mongod (127.0.0.1:27122, twin_test_indexes_e2e: Node's config allows EMAIL_PROVIDER=none only on an _e2e database), with the
 * twin-run guard preloaded (no .env, loopback only, never 27017).
 *
 *   node contract/indexes.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { startMongo } = require('../lib/mongo');
const { SERVER } = require('../lib/server');
const { FAKE_ENV } = require('../lib/sandbox');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'indexes.json');
const GUARD = path.join(__dirname, '..', 'twinrun', 'guard-preload.js');
const PORT = 27122;

const CHILD = `
const mongoose = require('mongoose');
const fs = require('node:fs');
const path = require('node:path');
(async () => {
  // Production's options (infrastructure/database/connection.js): no autoIndex, so only index-manager builds indexes.
  await mongoose.connect(process.env.TWIN_URI, { autoIndex: false, family: 4 });
  // Models registered as a real start registers them (bootstrap), then any file nothing required: the order
  // reconcileAll walks in.
  require('./src/infrastructure/bootstrap').bootstrap();
  const dir = path.join(process.cwd(), 'src', 'models');
  for (const f of fs.readdirSync(dir).filter((x) => x.endsWith('.js')).sort()) require(path.join(dir, f));
  // Step 3 of startup.js registers the migration log model before step 4.
  const MigrationRunner = require('./src/infrastructure/database/migration-runner');
  new MigrationRunner({ info() {}, warn() {}, error() {}, debug() {} }).initialize();
  const { reconcileAll, formatResults } = require('./src/infrastructure/database/index-manager');
  const fresh = formatResults(await reconcileAll(mongoose, { apply: true }), true);
  const again = formatResults(await reconcileAll(mongoose, { apply: true }), true);
  const collections = {};
  for (const name of (await mongoose.connection.db.listCollections().toArray()).map((c) => c.name).sort()) {
    collections[name] = await mongoose.connection.db.collection(name).indexes();
  }
  process.stdout.write(JSON.stringify({ report: { fresh, again }, collections }));
  await mongoose.disconnect();
})().catch((e) => { console.error(e); process.exit(1); });`;

async function main() {
  const check = process.argv.includes('--check');
  const mongo = await startMongo({ port: PORT, name: 'indexes' });
  try {
    const uri = mongo.uriFor('twin_test_indexes_e2e');
    const out = execFileSync(process.execPath, ['--require', GUARD, '-e', CHILD], {
      cwd: SERVER,
      // bootstrap() reads Node's config: the sandbox's fake values (no real credential), this database's URI.
      env: { ...FAKE_ENV, NODE_ENV: 'production', CORS_ORIGINS: 'https://app.twinrun.test', MONGODB_URI: uri, BACKUP_URI: uri, PATH: process.env.PATH, SYSTEMROOT: process.env.SYSTEMROOT || '', TWIN_URI: uri, TWINRUN_MONGO_PORT: String(PORT) },
      encoding: 'utf8',
      maxBuffer: 16 * 1024 * 1024,
    });
    const json = `${JSON.stringify({ about: 'Node index-manager reconcileAll on an empty database, then again (contract/indexes.js)', ...JSON.parse(out) }, null, 1)}\n`;
    const current = fs.existsSync(OUT) ? fs.readFileSync(OUT, 'utf8').replace(/\r\n/g, '\n') : null;
    if (check) {
      if (current !== json) {
        console.error('contract/indexes.json differs from what Node produces now');
        process.exitCode = 1;
      } else console.log('contract/indexes.json up to date');
    } else {
      fs.writeFileSync(OUT, json);
      const parsed = JSON.parse(json);
      console.log(`  ${Object.keys(parsed.collections).length} collections; ${parsed.report.fresh[0].trim()}; again: ${parsed.report.again[0].trim()}`);
    }
  } finally {
    await mongo.stop();
  }
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
