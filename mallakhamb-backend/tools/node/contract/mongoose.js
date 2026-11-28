#!/usr/bin/env node
'use strict';
/**
 * Mongoose write oracle (K60, 02 §6 rule 3): what Node's own Mongoose models store for the writes Java must make,
 * read back raw (canonical EJSON: key order and BSON types), for Java's MongooseCompat: contract/mongoose-writes.json.
 *
 * Runs Node's models on a private mongod (127.0.0.1:27124, twin_test_mongoose_e2e, the twin-run guard preloaded),
 * with the clock pinned so timestamps are fixed. Each case is a model, a write as Node's repository makes it, and the
 * documents the collection holds afterwards (ObjectIds Mongoose generated are masked by their order of appearance).
 *
 *   node contract/mongoose.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { startMongo } = require('../lib/mongo');
const { SERVER } = require('../lib/server');
const { FAKE_ENV } = require('../lib/sandbox');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'mongoose-writes.json');
const GUARD = path.join(__dirname, '..', 'twinrun', 'guard-preload.js');
const PORT = 27124;
const NOW = 1798000000000;
const USER = '64b000000000000000000001';
const COMP = '64c000000000000000000009';
const date = (ms) => ({ $date: { $numberLong: String(ms) } });
const oid = (hex) => ({ $oid: hex });
const J = (v) => JSON.stringify(v);

/**
 * The writes, as Node's code makes them (model, Mongoose method, EJSON arguments); Java's MongooseCompatMongoTest
 * replays the same list. `advance` moves the clock first (ms).
 */
const CASES = [
  { name: 'refresh: login (no competition)', model: 'RefreshToken', op: 'create', args: [J({ tokenHash: 'h1', userId: USER, userType: 'admin', family: 'f1', expiresAt: date(NOW + 7 * 864e5), competitionId: null, authTime: date(NOW) })] },
  { name: 'refresh: judge with a competition, no authTime', model: 'RefreshToken', op: 'create', args: [J({ tokenHash: 'h2', userId: oid(USER), userType: 'judge', family: 'f2', expiresAt: date(NOW + 7 * 864e5), competitionId: COMP, authTime: null })] },
  { name: 'refresh: fields in another order', model: 'RefreshToken', op: 'create', args: [J({ authTime: date(NOW - 1000), family: 'f3', userType: 'coach', expiresAt: date(NOW + 1), tokenHash: 'h3', userId: USER })] },
  { name: 'refresh: markUsed', model: 'RefreshToken', op: 'updateOne', advance: 5000, args: [J({ tokenHash: 'h1' }), J({ $set: { isUsed: true } })] },
  { name: 'refresh: revokeFamily', model: 'RefreshToken', op: 'updateMany', advance: 5000, args: [J({ family: 'f2' }), J({ $set: { isRevoked: true } })] },
  { name: 'refresh: revokeAllForUser (id as a string)', model: 'RefreshToken', op: 'updateMany', advance: 5000, args: [J({ userId: USER, isRevoked: false }), J({ $set: { isRevoked: true } })] },
  { name: 'refresh: update matching nothing', model: 'RefreshToken', op: 'updateOne', advance: 5000, args: [J({ tokenHash: 'nope' }), J({ $set: { isUsed: true } })] },
  { name: 'revocation: logout upsert', model: 'SessionRevocation', op: 'updateOne', args: [J({ _id: USER }), J({ $max: { revokedAt: date(NOW + 20000) }, $set: { expiresAt: date(NOW + 20000 + 7 * 864e5) } }), J({ upsert: true })] },
  { name: 'revocation: logout again', model: 'SessionRevocation', op: 'updateOne', advance: 1000, args: [J({ _id: USER }), J({ $max: { revokedAt: date(NOW + 21000) }, $set: { expiresAt: date(NOW + 21000 + 7 * 864e5) } }), J({ upsert: true })] },
];

const CHILD = `
const NOW = ${NOW};
// Only Date is faked (as the twin-run's clock-preload does): Mongoose's timestamps read new Date().
const FakeTimers = require(process.env.FAKE_TIMERS);
const clock = FakeTimers.install({ now: NOW, toFake: ['Date'] });
let now = NOW;
const tick = (ms) => { now += ms; clock.tick(ms); };
const RealDate = Date;
const mongoose = require('mongoose');
const { EJSON } = mongoose.mongo.BSON; // the driver's own bson (the top-level one is another major)
(async () => {
  await mongoose.connect(process.env.TWIN_URI, { autoIndex: false, family: 4 });
  require('./src/infrastructure/bootstrap').bootstrap();
  // then every model file (some are required lazily, SessionRevocation among them)
  const fs = require('node:fs');
  for (const f of fs.readdirSync('./src/models').filter((x) => x.endsWith('.js')).sort()) require('./src/models/' + f);
  const db = mongoose.connection.db;
  const cases = JSON.parse(process.env.CASES);
  const out = [];
  for (const c of cases) {
    if (c.advance) tick(c.advance);
    const Model = mongoose.model(c.model);
    const args = c.args.map((a) => EJSON.parse(a, { relaxed: false }));
    await Model[c.op](...args);
    const docs = await db.collection(Model.collection.collectionName).find({}).sort({ _id: 1 }).toArray();
    out.push({ ...c, now, documents: docs.map((d) => EJSON.stringify(d, { relaxed: false })) });
  }
  process.stdout.write(JSON.stringify(out));
  await mongoose.disconnect();
})().catch((e) => { console.error(e); process.exit(1); });`;

/** Mask ObjectIds Mongoose generated (not the fixed test ones) by order of first appearance. */
function mask(cases) {
  const seen = new Map();
  const fixed = new Set([USER, COMP]); // the cases' own ids
  return cases.map((c) => ({
    ...c,
    documents: c.documents.map((d) => d.replace(/\{"\$oid":"([0-9a-f]{24})"\}/g, (m, id) => {
      if (fixed.has(id)) return m;
      if (!seen.has(id)) seen.set(id, `<oid${seen.size + 1}>`);
      return `{"$oid":"${seen.get(id)}"}`;
    })),
  }));
}

async function main() {
  const check = process.argv.includes('--check');
  const mongo = await startMongo({ port: PORT, name: 'mongoose' });
  try {
    const uri = mongo.uriFor('twin_test_mongoose_e2e');
    const raw = execFileSync(process.execPath, ['--require', GUARD, '-e', CHILD], {
      cwd: SERVER,
      env: { ...FAKE_ENV, NODE_ENV: 'production', CORS_ORIGINS: 'https://app.twinrun.test', MONGODB_URI: uri, BACKUP_URI: uri, PATH: process.env.PATH, SYSTEMROOT: process.env.SYSTEMROOT || '', TWIN_URI: uri, TWINRUN_MONGO_PORT: String(PORT), FAKE_TIMERS: require.resolve('@sinonjs/fake-timers'), CASES: JSON.stringify(CASES) },
      encoding: 'utf8',
      maxBuffer: 16 * 1024 * 1024,
    });
    const json = `${JSON.stringify({ about: 'Generated by tools/node/contract/mongoose.js from Node\'s Mongoose models on a private mongod; do not edit.', start: NOW, cases: mask(JSON.parse(raw)) }, null, 1)}\n`;
    if (check) {
      const current = fs.existsSync(OUT) ? fs.readFileSync(OUT, 'utf8') : null;
      if (current !== json) { console.error('contract/mongoose-writes.json differs from what Node writes now'); process.exitCode = 1; } else console.log('mongoose-writes: up to date');
    } else {
      fs.writeFileSync(OUT, json);
      console.log(`mongoose-writes: ${JSON.parse(json).cases.length} cases`);
    }
  } finally {
    await mongo.stop();
  }
}

main().catch((e) => { console.error(e); process.exitCode = 1; });
