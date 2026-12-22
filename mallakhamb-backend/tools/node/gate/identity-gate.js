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
 *
 * Realtime (Stage 5): Java serves Socket.IO on its own SOCKET_PORT, but the SPA opens its socket at the API origin.
 * So :5010 is a small loopback front proxy, the local stand-in for the production Caddy route: /socket.io/* (HTTP and
 * the WebSocket upgrade) to SOCKET_PORT, everything else to Java's HTTP port. The meet has a running boys' Under14
 * category, two submitted teams and a Pole panel (Senior Judge, Judge 1-3) plus a Scorer, for the socket screens.
 */
const fs = require('node:fs');
const path = require('node:path');
const { spawn } = require('node:child_process');
const http = require('node:http');
const net = require('node:net');
const { MongoClient, BSON } = require('mongodb');
const { startMongo } = require('../lib/mongo');
const { requireServer } = require('../lib/server');

const BACKEND = path.resolve(__dirname, '..', '..', '..');
const WAR = path.join(BACKEND, 'app', 'build', 'libs', 'mallakhamb-backend.war');
const MONGO_PORT = 27140;
const DB = 'twin_test_gate_e2e';
const PORT = 5010; // the front proxy
const HTTP_PORT = 5011; // Java's HTTP
const SOCKET_PORT = 5012; // Java's Socket.IO
const WEB_ORIGIN = 'http://localhost:5179';
const bcrypt = requireServer('node_modules/bcryptjs');

/** One account per role (test fixtures, this database only). */
const GATE_ACCOUNTS = {
  superadmin: { email: 'gate.super@gate.test', password: 'Gate-Super-1' },
  admin: { email: 'gate.admin@gate.test', password: 'Gate-Admin-1' },
  coach: { email: 'gate.coach@gate.test', password: 'Gate-Coach-1' },
  player: { email: 'gate.player@gate.test', loginId: 'gate.player.010112', password: 'Gate-Player-1' },
  judge: { email: 'gate.judge@gate.test', password: 'Gate-Judge-1' }, // the Senior Judge
  judge1: { email: 'gate.judge1@gate.test', password: 'Gate-Judge-2' },
  judge2: { email: 'gate.judge2@gate.test', password: 'Gate-Judge-3' },
  judge3: { email: 'gate.judge3@gate.test', password: 'Gate-Judge-4' },
  scorer: { email: 'gate.scorer@gate.test', password: 'Gate-Scorer-1' },
};

const now = Date.now();
const oid = (hex) => ({ $oid: hex });
const date = (ms) => ({ $date: { $numberLong: String(ms) } });
const hash = (p) => bcrypt.hashSync(p, 10);
const base = { createdAt: date(now), updatedAt: date(now), __v: 0 };
const COMP = '65a0000000000000000000c1';
/** [n, account, first name, seat, judgeNo]: the Pole panel and a Scorer. */
const JUDGES = [[1, 'judge', 'Gate', 'Senior Judge', 1], [2, 'judge1', 'Jai', 'Judge 1', 2], [3, 'judge2', 'Kiran', 'Judge 2', 3], [4, 'judge3', 'Lata', 'Judge 3', 4], [5, 'scorer', 'Mira', 'Scorer', 0]];
const KIDS = [[1, 'Arun'], [2, 'Bala'], [3, 'Chetan'], [4, 'Dev'], [5, 'Eshan'], [6, 'Farhan']];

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
      ...KIDS.map(([n, firstName]) => ({ _id: oid(`65a00000000000000000020${n}`), firstName, lastName: 'Rao', gender: 'Male', dateOfBirth: date(Date.parse('2013-05-01')), isActive: true, levelTeams: [], ...base })),
      { _id: oid('65a0000000000000000000d1'), firstName: 'Gate', lastName: 'Player', loginId: GATE_ACCOUNTS.player.loginId, emailType: 'self', email: GATE_ACCOUNTS.player.email, password: hash(GATE_ACCOUNTS.player.password), gender: 'Male', dateOfBirth: date(Date.parse('2012-01-01')), isActive: true, levelTeams: [], ...base },
    ],
    judges: JUDGES.map(([n, key, first]) => ({ _id: oid(`65a0000000000000000000e${n}`), firstName: first, lastName: 'Judge', email: GATE_ACCOUNTS[key].email, password: hash(GATE_ACCOUNTS[key].password), isActive: true, ...base })),
    judgeassignments: JUDGES.map(([n, , , judgeType, judgeNo]) => ({ _id: oid(`65a0000000000000000000f${n}`), judgeAccount: oid(`65a0000000000000000000e${n}`), competition: oid(COMP), competitionTypes: ['competition_1'], gender: 'Male', ageGroup: 'Under14', apparatus: 'Pole Mallakhamb', judgeNo, judgeType, isActive: true, ...base })),
    teams: [[1, 'Gate Tigers'], [2, 'Gate Hawks']].map(([n, name]) => ({ _id: oid(`65a00000000000000000010${n}`), name, coach: oid('65a0000000000000000000b1'), coCoaches: [], isActive: true, ...base })),
    competitions: [
      { _id: oid(COMP), name: 'Gate Cup', level: 'state', place: 'Pune', year: 2026, startDate: date(now), endDate: date(now + 3 * 864e5), status: 'ongoing', competitionTypes: ['competition_1'], apparatusConfig: { competition_1: ['Pole Mallakhamb', 'Rope Mallakhamb'] }, ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }], customAgeGroups: [], registeredTeams: [1, 2].map((t) => ({ team: oid(`65a00000000000000000010${t}`), coach: oid('65a0000000000000000000b1'), isSubmitted: true, isActive: true, players: KIDS.filter(([n]) => (n <= 3) === (t === 1)).map(([n]) => ({ player: oid(`65a00000000000000000020${n}`), gender: 'Male', ageGroup: 'Under14', apparatus: { competition_1: ['Pole Mallakhamb'] } })) })), admins: [oid('65a0000000000000000000a2')], isDeleted: false, ...base },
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
    PORT: String(HTTP_PORT),
    SOCKET_PORT: String(SOCKET_PORT),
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
  const proxy = frontProxy();
  const stop = async () => {
    proxy.close();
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

/** The Caddy stand-in: /socket.io/* to SOCKET_PORT, the rest to HTTP_PORT, WebSocket upgrades piped as bytes. */
function frontProxy() {
  const target = (url) => (url.startsWith('/socket.io/') ? SOCKET_PORT : HTTP_PORT);
  const server = http.createServer((req, res) => {
    const up = http.request({ host: '127.0.0.1', port: target(req.url), method: req.method, path: req.url, headers: req.headers }, (r) => {
      res.writeHead(r.statusCode, r.rawHeaders);
      r.pipe(res);
    });
    up.on('error', () => { res.writeHead(502); res.end(); });
    req.pipe(up);
  });
  server.on('upgrade', (req, socket, head) => {
    const up = net.connect(target(req.url), '127.0.0.1', () => {
      const lines = [`${req.method} ${req.url} HTTP/1.1`];
      for (let i = 0; i < req.rawHeaders.length; i += 2) lines.push(`${req.rawHeaders[i]}: ${req.rawHeaders[i + 1]}`);
      up.write(lines.join('\r\n') + '\r\n\r\n');
      up.write(head);
      up.pipe(socket).pipe(up);
    });
    up.on('error', () => socket.destroy());
    socket.on('error', () => up.destroy());
  });
  server.listen(PORT, '127.0.0.1');
  return server;
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
