#!/usr/bin/env node
'use strict';
/**
 * Identity gate (I5): the Spring Boot war on a private MongoDB (127.0.0.1:27140, twin_test_gate_e2e, never 27017)
 * seeded with one account of every role, for the real Web app to sign in against (launch config web-java-gate).
 *
 *   node gate/identity-gate.js        # builds nothing: run ./gradlew :app:bootWar first
 *
 * The accounts are throwaway test fixtures for this local database only (GATE_ACCOUNTS below). The server runs in
 * development, as `npm run dev` runs Node: cookies SameSite=Lax without Secure, so http://localhost works.
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const { MongoClient, BSON } = require('mongodb');
const { startMongo } = require('../lib/mongo');
const { requireServer } = require('../lib/server');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const WAR = path.join(BACKEND, 'app', 'build', 'libs', 'mallakhamb-backend.war');
const MONGO_PORT = 27140;
const DB = 'twin_test_gate_e2e';
const PORT = 5010;
const WEB_ORIGIN = 'http://localhost:5179';
const bcrypt = requireServer('node_modules/bcryptjs');

/** One account per role (test fixtures, this database only). */
const GATE_ACCOUNTS = {
  superadmin: { email: 'gate.super@gate.test', password: 'Gate-Super-1' },
  admin: { email: 'gate.admin@gate.test', password: 'Gate-Admin-1' },
  coach: { email: 'gate.coach@gate.test', password: 'Gate-Coach-1' },
  player: { email: 'gate.player@gate.test', loginId: 'gate.player.010112', password: 'Gate-Player-1' },
  judge: { email: 'gate.judge@gate.test', password: 'Gate-Judge-1' },
};

const now = Date.now();
const oid = (hex) => ({ $oid: hex });
const date = (ms) => ({ $date: { $numberLong: String(ms) } });
const hash = (p) => bcrypt.hashSync(p, 10);
const base = { createdAt: date(now), updatedAt: date(now), __v: 0 };
const COMP = '65a0000000000000000000c1';

function seed() {
  return {
    admins: [
      { _id: oid('65a0000000000000000000a1'), name: 'Gate Super', email: GATE_ACCOUNTS.superadmin.email, password: hash(GATE_ACCOUNTS.superadmin.password), role: 'superadmin', isActive: true, competitions: [], ...base },
      { _id: oid('65a0000000000000000000a2'), name: 'Gate Admin', email: GATE_ACCOUNTS.admin.email, password: hash(GATE_ACCOUNTS.admin.password), role: 'admin', isActive: true, competitions: [oid(COMP)], ...base },
    ],
    coaches: [
      { _id: oid('65a0000000000000000000b1'), firstName: 'Gate', lastName: 'Coach', email: GATE_ACCOUNTS.coach.email, phone: '9000000101', password: hash(GATE_ACCOUNTS.coach.password), isActive: true, ...base },
    ],
    players: [
      { _id: oid('65a0000000000000000000d1'), firstName: 'Gate', lastName: 'Player', loginId: GATE_ACCOUNTS.player.loginId, emailType: 'self', email: GATE_ACCOUNTS.player.email, password: hash(GATE_ACCOUNTS.player.password), gender: 'Male', dateOfBirth: date(Date.parse('2012-01-01')), isActive: true, levelTeams: [], ...base },
    ],
    judges: [
      { _id: oid('65a0000000000000000000e1'), firstName: 'Gate', lastName: 'Judge', email: GATE_ACCOUNTS.judge.email, password: hash(GATE_ACCOUNTS.judge.password), isActive: true, ...base },
    ],
    judgeassignments: [
      { _id: oid('65a0000000000000000000f1'), judgeAccount: oid('65a0000000000000000000e1'), competition: oid(COMP), competitionTypes: ['competition_1'], gender: 'Male', ageGroup: 'Under14', apparatus: 'pole', judgeNo: 1, judgeType: 'Senior Judge', isActive: true, ...base },
    ],
    competitions: [
      { _id: oid(COMP), name: 'Gate Cup', level: 'state', place: 'Pune', year: 2026, startDate: date(now), endDate: date(now + 3 * 864e5), status: 'ongoing', competitionTypes: ['competition_1'], ageGroups: [], customAgeGroups: [], registeredTeams: [], admins: [oid('65a0000000000000000000a2')], isDeleted: false, ...base },
    ],
  };
}

async function main() {
  if (!fs.existsSync(WAR)) throw new Error(`no ${WAR}: run ./gradlew :app:bootWar first`);
  const mongo = await startMongo({ port: MONGO_PORT, name: 'gate' });
  const uri = mongo.uriFor(DB);
  const client = new MongoClient(uri, { directConnection: true });
  await client.connect();
  const db = client.db(DB);
  await db.dropDatabase();
  for (const [coll, docs] of Object.entries(seed())) {
    await db.collection(coll).insertMany(docs.map((d) => BSON.EJSON.parse(JSON.stringify(d), { relaxed: false })));
  }
  await client.close();
  console.log(`gate: seeded ${DB}; accounts in tools/node/gate/identity-gate.js`);

  const env = {
    PATH: process.env.PATH,
    SYSTEMROOT: process.env.SYSTEMROOT || '',
    TEMP: process.env.TEMP || '',
    TMP: process.env.TMP || '',
    PORT: String(PORT),
    NODE_ENV: 'development',
    MONGODB_URI: uri,
    BACKUP_URI: uri,
    JWT_SECRET: 'gate-only-not-a-secret-0123456789abcdef0123456789abcdef',
    CSRF_SECRET: 'gate-only-not-a-secret-csrf-0123456789abcdef0123456789',
    CORS_ORIGINS: WEB_ORIGIN,
    CLIENT_URL: WEB_ORIGIN,
    FRONTEND_URL: WEB_ORIGIN,
    EMAIL_PROVIDER: 'none',
    RATE_LIMIT_ENABLED: 'false',
    RAZORPAY_KEY_ID: '',
    RAZORPAY_KEY_SECRET: '',
  };
  const java = spawn('java', ['-jar', WAR], { cwd: BACKEND, env, stdio: 'inherit' });
  const stop = async () => {
    java.kill();
    await mongo.stop();
    process.exit(0);
  };
  process.on('SIGINT', stop);
  process.on('SIGTERM', stop);
  java.on('exit', async (code) => {
    await mongo.stop();
    process.exit(code ?? 0);
  });
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
