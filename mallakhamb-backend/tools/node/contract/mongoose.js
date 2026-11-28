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
const ADMIN = '64a0000000000000000000a1';
const COACH = '64a0000000000000000000a2';
const P1 = '64a0000000000000000000a3';
const P2 = '64a0000000000000000000a4';
const P3 = '64a0000000000000000000a5';
const JUDGE = '64a0000000000000000000a6';
const COACH2 = '64a0000000000000000000a7';
const COACH3 = '64a0000000000000000000a8';
const TEAM = '64f0000000000000000000f1';
const GONE = '64f0000000000000000000f9';
const JA = '64a0000000000000000000b8';
const JB = '64a0000000000000000000b9';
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
  // Identity I2: accounts seeded raw (stored key order is not the schema's), then read as the repositories read them
  // (BaseRepository.findOne/findById, always .lean()): the select:false paths stay out unless opted in with '+'.
  { name: 'seed: admin', model: 'Admin', op: 'seed', args: [J({ _id: oid(ADMIN), email: 'admin@x.test', name: 'Ada', password: '$2a$04$hash', role: 'admin', isActive: true, competitions: [oid(COMP)], loginAttempts: 2, lockUntil: null, resetPasswordToken: 'r', resetPasswordExpires: date(NOW), resetPasswordAttempts: 1, createdAt: date(NOW - 9e6), updatedAt: date(NOW - 9e6), __v: 0 })] },
  { name: 'seed: coach', model: 'Coach', op: 'seed', args: [J({ _id: oid(COACH), firstName: 'Cy', lastName: 'Coach', email: 'coach@x.test', password: '$2a$04$c', playerDefaultPassword: 'enc', playerDefaultPasswordSetAt: date(NOW), isActive: true, createdAt: date(NOW - 9e6), updatedAt: date(NOW - 9e6), __v: 0 })] },
  { name: 'seed: player (own email)', model: 'Player', op: 'seed', args: [J({ _id: oid(P1), firstName: 'Pia', lastName: 'One', loginId: 'pia.one.010110', emailType: 'self', email: 'kid@x.test', password: '$2a$04$p', gender: 'Female', isActive: true, levelTeams: [], __v: 0 })] },
  { name: 'seed: player (guardian email)', model: 'Player', op: 'seed', args: [J({ _id: oid(P2), firstName: 'Pat', lastName: 'Two', loginId: 'pat.two.020210', emailType: 'guardian', email: 'kid@x.test', password: '$2a$04$q', __v: 0 })] },
  { name: 'seed: player (no emailType)', model: 'Player', op: 'seed', args: [J({ _id: oid(P3), firstName: 'Old', lastName: 'Three', email: 'old@x.test', password: '$2a$04$o', loginAttempts: 4, lockUntil: date(NOW + 6e5) })] },
  { name: 'seed: judge account', model: 'JudgeAccount', op: 'seed', args: [J({ _id: oid(JUDGE), firstName: 'Jo', lastName: 'Judge', email: 'judge@x.test', isActive: true, __v: 0 })] },
  { name: 'find: admin by id (middleware)', model: 'Admin', op: 'findById', args: [J({ id: ADMIN })] },
  { name: 'find: admin login lookup', model: 'Admin', op: 'findOne', args: [J({ email: 'admin@x.test' }), J({ select: '+password +loginAttempts +lockUntil' })] },
  { name: 'find: email cast by the schema (trim)', model: 'Admin', op: 'findOne', args: [J({ email: '  admin@x.test ' })] },
  { name: 'find: coach by id hides the default player password', model: 'Coach', op: 'findById', args: [J({ id: COACH })] },
  { name: 'find: player own email skips the guardian copy', model: 'Player', op: 'findOne', args: [J({ email: 'kid@x.test', $or: [{ emailType: 'self' }, { emailType: { $exists: false } }, { emailType: null }] }), J({ select: '+password +loginAttempts +lockUntil' })] },
  { name: 'find: player with no emailType', model: 'Player', op: 'findOne', args: [J({ email: 'old@x.test', $or: [{ emailType: 'self' }, { emailType: { $exists: false } }, { emailType: null }] }), J({ select: '+password +loginAttempts +lockUntil' })] },
  { name: 'find: player by login id', model: 'Player', op: 'findOne', args: [J({ loginId: 'pat.two.020210' }), J({ select: '+password +loginAttempts +lockUntil' })] },
  { name: 'find: judge account without a password', model: 'JudgeAccount', op: 'findOne', args: [J({ email: 'judge@x.test' }), J({ select: '+password +loginAttempts +lockUntil' })] },
  { name: 'find: nobody', model: 'Coach', op: 'findById', args: [J({ id: USER })] },
  // persistLockoutState: Model.updateOne({ _id: user._id }, { $set: state })
  { name: 'lockout: failed attempt', model: 'Admin', op: 'updateOne', advance: 1000, args: [J({ _id: oid(ADMIN) }), J({ $set: { loginAttempts: 3, lockUntil: null } })] },
  { name: 'lockout: locked', model: 'Player', op: 'updateOne', advance: 1000, args: [J({ _id: oid(P1) }), J({ $set: { loginAttempts: 5, lockUntil: date(NOW + 9e5) } })] },
  { name: 'lockout: cleared', model: 'Player', op: 'updateOne', advance: 1000, args: [J({ _id: oid(P3) }), J({ $set: { loginAttempts: 0, lockUntil: null } })] },
  // Identity I6a: schema validation as `new Model(input).validate()` runs it (the registrations' model-level checks):
  // the document it validates, or the ValidationError's message and each path's error in Mongoose's order.
  ...[
    ['coach: valid', 'Coach', { firstName: 'Cy', lastName: 'Coach', email: '  Cy.Coach@X.io ', phone: '9000000001', password: 'Coach-Pass-1' }],
    ['coach: nothing', 'Coach', {}],
    ['coach: short password', 'Coach', { firstName: 'Cy', email: 'cy@x.test', password: 'abc' }],
    ['coach: email the schema refuses (+)', 'Coach', { firstName: 'Cy', email: 'a+b@x.test', password: 'Coach-Pass-1' }],
    ['coach: four-letter TLD', 'Coach', { firstName: 'Cy', email: 'cy@x.tests', password: 'Coach-Pass-1' }],
    ['coach: empty first name, null password', 'Coach', { firstName: '', email: 'cy@x.test', password: null }],
    ['coach: every field wrong', 'Coach', { firstName: '', email: 'nope', password: 'short' }],
    ['coach: every field wrong, keys reversed', 'Coach', { password: 'short', email: 'nope', firstName: '' }],
    ['coach: one missing, two wrong', 'Coach', { password: 'short', lastName: 'C', email: 'nope' }],
    ['coach: unknown keys dropped', 'Coach', { firstName: 'Cy', email: 'cy@x.test', password: 'Coach-Pass-1', role: 'admin', isActive: false }],
    ['admin: valid', 'Admin', { name: 'Ada', email: 'ADA@x.test', password: 'Admin-Pass-1', role: 'admin' }],
    ['admin: nothing', 'Admin', {}],
    ['admin: loose email rule, bad role', 'Admin', { name: 'Ada', email: 'a+b@x', password: 'Admin-Pass-1', role: 'boss' }],
    ['admin: a + address is fine', 'Admin', { name: 'Ada', email: 'a+b@x.io', password: 'Admin-Pass-1' }],
    ['judge account: valid', 'JudgeAccount', { firstName: 'Jo', lastName: 'Judge', email: 'jo@x.io', phone: '9000000002', password: 'Judge-Pass-1', certificationLevel: 'National', stateUnit: ' MH ' }],
    ['judge account: bad level', 'JudgeAccount', { firstName: 'Jo', email: 'jo@x.test', password: 'Judge-Pass-1', certificationLevel: 'Gold' }],
    ['judge account: null level', 'JudgeAccount', { firstName: 'Jo', email: 'jo@x.test', password: 'Judge-Pass-1', certificationLevel: null }],
    ['account request: email change needs the new email', 'AccountRequest', { kind: 'email-change' }],
  ].map(([name, model, input]) => ({ name: `validate: ${name}`, model, op: 'validate', args: [J(input)] })),
  // Identity I6b: populate, sorted finds, findOneAndUpdate with update validators, and save() of a loaded document
  { name: 'seed: a team', model: 'Team', op: 'seed', args: [J({ _id: oid(TEAM), name: 'Tigers', coach: oid(COACH2), description: 'x', isActive: true, createdAt: date(NOW - 5e6), updatedAt: date(NOW - 5e6), __v: 0 })] },
  { name: 'seed: a coach with a team', model: 'Coach', op: 'seed', args: [J({ _id: oid(COACH2), firstName: 'Tia', lastName: 'Two', email: 'tia@x.io', password: '$2a$04$t', team: oid(TEAM), isActive: true, playerDefaultPassword: 'enc', __v: 0 })] },
  { name: 'seed: a coach whose team is gone', model: 'Coach', op: 'seed', args: [J({ _id: oid(COACH3), firstName: 'Lou', email: 'lou@x.io', password: '$2a$04$l', team: oid(GONE), isActive: true, __v: 0 })] },
  { name: 'populate: the team', model: 'Coach', op: 'populate', args: [J({ id: COACH2 }), J({ path: 'team' })] },
  { name: 'populate: a missing team is null', model: 'Coach', op: 'populate', args: [J({ id: COACH3 }), J({ path: 'team' })] },
  { name: 'populate: no team at all', model: 'Coach', op: 'populate', args: [J({ id: COACH }), J({ path: 'team' })] },
  { name: 'seed: an older seat', model: 'Judge', op: 'seed', args: [J({ _id: oid('64e0000000000000000000a1'), judgeAccount: oid(JUDGE), competition: oid(COMP), gender: 'Male', ageGroup: 'Under14', judgeNo: 1, judgeType: 'Judge 1', isActive: true, createdAt: date(NOW - 9e6), __v: 0 })] },
  { name: 'seed: a newer seat', model: 'Judge', op: 'seed', args: [J({ _id: oid('64e0000000000000000000a2'), judgeAccount: oid(JUDGE), competition: oid(COMP), gender: 'Female', ageGroup: 'Under16', judgeNo: 2, judgeType: 'Scorer', apparatus: 'rope', isActive: true, createdAt: date(NOW - 1e6), __v: 0 })] },
  { name: 'seed: an inactive seat', model: 'Judge', op: 'seed', args: [J({ _id: oid('64e0000000000000000000a3'), judgeAccount: oid(JUDGE), competition: oid(COMP), judgeNo: 3, judgeType: 'Judge 3', isActive: false, createdAt: date(NOW - 2e6), __v: 0 })] },
  { name: 'find: seats newest first, some fields', model: 'Judge', op: 'findSorted', args: [J({ judgeAccount: JUDGE, isActive: { $ne: false } }), J({ select: 'competition gender ageGroup competitionTypes apparatus judgeNo judgeType isActive', sort: { createdAt: -1 } })] },
  { name: 'seed: a judge account to edit', model: 'JudgeAccount', op: 'seed', args: [J({ _id: oid(JA), firstName: 'Ed', lastName: 'It', email: 'ed@x.io', phone: '9000000003', password: '$2a$04$e', certificationLevel: 'State', isActive: true, loginAttempts: 2, createdAt: date(NOW - 9e6), updatedAt: date(NOW - 9e6), __v: 0 })] },
  { name: 'update: a valid edit', model: 'JudgeAccount', op: 'findOneAndUpdate', advance: 1000, args: [J({ _id: JA }), J({ $set: { firstName: '  Edd ', phone: '', certificationLevel: 'National' } })] },
  { name: 'update: update validators', model: 'JudgeAccount', op: 'findOneAndUpdate', advance: 1000, args: [J({ _id: JA }), J({ $set: { firstName: '', certificationLevel: 'Gold', email: 'nope' } })] },
  { name: 'update: nothing matches', model: 'JudgeAccount', op: 'findOneAndUpdate', args: [J({ _id: GONE }), J({ $set: { firstName: 'X' } })] },
  { name: 'save: a new password', model: 'JudgeAccount', op: 'saveSet', advance: 1000, args: [J({ id: JA }), J({ password: 'Judge-Pass-7', loginAttempts: 0, lockUntil: null })] },
  { name: 'save: a password too short', model: 'JudgeAccount', op: 'saveSet', advance: 1000, args: [J({ id: JA }), J({ password: 'short' })] },
  { name: 'seed: a legacy account the schema now refuses', model: 'JudgeAccount', op: 'seed', args: [J({ _id: oid(JB), firstName: 'Leg', email: 'legacy@x.test', password: '$2a$04$g', isActive: true, __v: 0 })] },
  { name: 'save: a legacy account', model: 'JudgeAccount', op: 'saveSet', advance: 1000, args: [J({ id: JB }), J({ password: 'Judge-Pass-8' })] },
  { name: 'save: unchanged values are not written', model: 'JudgeAccount', op: 'saveSet', advance: 1000, args: [J({ id: JA }), J({ firstName: 'Edd', lockUntil: null })] },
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
    const coll = db.collection(Model.collection.collectionName);
    if (c.op === 'seed') {
      await coll.insertOne(args[0]);
    } else if (c.op === 'populate' || c.op === 'findSorted') {
      const q = c.op === 'populate'
        ? Model.findById(String(args[0].id)).populate(args[1].path)
        : Model.find(args[0]).select(args[1].select).sort(JSON.parse(c.args[1]).sort); // plain numbers, not EJSON's Int32
      const found = await q.lean().exec();
      const one = (d) => EJSON.stringify(d, { relaxed: false });
      out.push({ ...c, now, result: found == null ? null : Array.isArray(found) ? found.map(one) : one(found) });
      continue;
    } else if (c.op === 'findOneAndUpdate' || c.op === 'saveSet') {
      let result;
      try {
        if (c.op === 'findOneAndUpdate') {
          const found = await Model.findOneAndUpdate(args[0], args[1], { new: true, runValidators: true }).lean().exec();
          result = { value: found == null ? null : EJSON.stringify(found, { relaxed: false }) };
        } else {
          const d = await Model.findById(String(args[0].id)).select('+password');
          d.set(args[1]);
          if (args[1].password) d.markModified('password');
          await d.save();
          const plain = d.toObject();
          delete plain.password;
          result = { value: EJSON.stringify(plain, { relaxed: false }) };
        }
      } catch (e) {
        result = { name: e.name, message: e.message, errors: Object.fromEntries(Object.entries(e.errors || {}).map(([k, v]) => [k, { kind: v.kind, message: v.message }])) };
      }
      const docs = await coll.find({}).sort({ _id: 1 }).toArray();
      out.push({ ...c, now, result, documents: docs.map((d) => EJSON.stringify(d, { relaxed: false })) });
      continue;
    } else if (c.op === 'validate') {
      const d = new Model(args[0]);
      let result;
      try {
        await d.validate();
        result = { valid: EJSON.stringify(d.toObject(), { relaxed: false }) };
      } catch (e) {
        result = { name: e.name, message: e.message, errors: Object.fromEntries(Object.entries(e.errors || {}).map(([k, v]) => [k, { kind: v.kind, message: v.message }])) };
      }
      out.push({ ...c, now, result });
      continue;
    } else if (c.op === 'findOne' || c.op === 'findById') {
      let q = c.op === 'findById' ? Model.findById(String(args[0].id)) : Model.findOne(args[0]);
      if (args[1] && args[1].select) q = q.select(args[1].select);
      const found = await q.lean().exec();
      out.push({ ...c, now, result: found == null ? null : EJSON.stringify(found, { relaxed: false }) });
      continue;
    } else {
      await Model[c.op](...args);
    }
    const docs = await coll.find({}).sort({ _id: 1 }).toArray();
    out.push({ ...c, now, documents: docs.map((d) => EJSON.stringify(d, { relaxed: false })) });
  }
  process.stdout.write(JSON.stringify(out));
  await mongoose.disconnect();
})().catch((e) => { console.error(e); process.exit(1); });`;

/**
 * Mask ObjectIds Mongoose generated by order of first appearance. The cases' own ids all start with 64 (generated
 * ones start with the pinned clock's seconds, 6b...) and are kept.
 */
function mask(cases) {
  const seen = new Map();
  const one = (d) => d.replace(/\{"\$oid":"([0-9a-f]{24})"\}/g, (m, id) => {
    if (id.startsWith('64')) return m;
    if (!seen.has(id)) seen.set(id, `<oid${seen.size + 1}>`);
    return `{"$oid":"${seen.get(id)}"}`;
  });
  const hashOf = (d) => d.replace(/\$2[aby]\$12\$[./A-Za-z0-9]{53}/g, '<bcrypt12>');
  return cases.map((c) => {
    if (c.documents && c.result && typeof c.result === 'object') {
      return { ...c, documents: c.documents.map((d) => hashOf(one(d))), result: c.result.value ? { value: hashOf(one(c.result.value)) } : c.result };
    }
    if (Array.isArray(c.result)) return { ...c, result: c.result.map(one) };
    if (c.documents) return { ...c, documents: c.documents.map((d) => hashOf(one(d))) };
    if (c.result && typeof c.result === 'object') return { ...c, result: c.result.valid ? { valid: one(c.result.valid) } : c.result };
    return { ...c, result: c.result == null ? null : one(c.result) };
  });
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
