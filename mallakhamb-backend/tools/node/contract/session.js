#!/usr/bin/env node
'use strict';
/**
 * Session oracle (identity I4, K66): Node's real server in production (as contract/login.js runs it: private mongod,
 * frozen clock, the SPA's CSRF flow) answering what a signed-in browser does next: GET /api/auth/me, POST
 * /api/auth/set-competition, POST /api/auth/refresh (rotation, reuse of a spent token, the 30-day cap, a legacy cookie
 * of another role) and POST /api/auth/logout: contract/session.json.
 *
 * Each actor is a browser with its own cookie jar (cookie paths honoured, cleared cookies dropped), so a step sends
 * what the browser would. A step is { name, actor, method, path, userType (X-User-Type), body, bearer (send the
 * actor's last login token as Authorization), prep }; prep copies another actor's jar ({ copy }) or puts a cookie in
 * ({ cookie: [name, value] }, value '<seed:NAME>' for a seeded refresh token). Recorded per step: status, Set-Cookie,
 * the rate-limit headers, Content-Type, body and the collections that changed, masked as contract/login.js masks.
 *
 *   node contract/session.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { MongoClient, BSON } = require('mongodb');
const { startMongo } = require('../lib/mongo');
const { startNodeServer, DEFAULT_SEED, TWIN_SETTINGS } = require('../twinrun/node-server');
const { requireServer } = require('../lib/server');
const L = require('./login');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'session.json');
const MONGO_PORT = 27130;
const NODE_PORT = 5121;
const DB = 'twin_test_session_e2e';
const COLLECTIONS = ['admins', 'coaches', 'players', 'judges', 'refreshtokens', 'sessionrevocations'];
const A = '/api/auth';

/** Refresh tokens the oracle seeds: their raw value is sent by a step, their hash is stored. */
const SEEDED = {
  expired: 'e'.repeat(80),
  thirtyDays: 'd'.repeat(80),
};

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.competitions = [...s.competitions, { _id: L.oid(L.COMP), name: 'Home Meet', level: 'district', place: 'Nashik', status: 'ongoing', registeredTeams: [], ageGroups: [], isDeleted: false, ...base }];
  const record = (raw, over) => ({ _id: L.oid(over.id), tokenHash: crypto.createHash('sha256').update(raw).digest('hex'), userId: L.oid('64a0000000000000000000a1'), userType: 'admin', competitionId: null, family: over.family, expiresAt: L.date(over.expiresAt), isUsed: false, isRevoked: false, authTime: L.date(over.authTime), ...base });
  s.refreshtokens = [
    record(SEEDED.expired, { id: '64d0000000000000000000f1', family: 'seed-family-expired', expiresAt: L.NOW - 1000, authTime: L.NOW - 9 * 864e5 }),
    record(SEEDED.thirtyDays, { id: '64d0000000000000000000f2', family: 'seed-family-old', expiresAt: L.NOW + 864e5, authTime: L.NOW - 31 * 864e5 }),
  ];
  return s;
}

/**
 * A coach access token from a minute before the frozen clock, signed with the twin-run's (non-secret) JWT_SECRET as
 * Node's TokenService signs: with the clock frozen, every token Node issues has the logout's own second, which a
 * logout does not revoke; this one it does.
 */
const OLD_COACH_TOKEN = requireServer('node_modules/jsonwebtoken').sign(
  { userId: '64a0000000000000000000c1', userType: 'coach', auth_time: L.NOW / 1000 - 60, iat: L.NOW / 1000 - 60 },
  TWIN_SETTINGS.JWT_SECRET,
  { expiresIn: '1d' },
);

const login = (actor, role, body) => ({ name: `${actor}: ${role} login`, actor, method: 'POST', path: L.P[role], body });
const ADMIN = { email: 'admin@x.test', password: 'Admin-Pass-1' };

const STEPS = [
  login('admin', 'admin', ADMIN),
  { name: 'me: admin', actor: 'admin', method: 'GET', path: `${A}/me` },
  { name: 'me: admin, X-User-Type admin', actor: 'admin', method: 'GET', path: `${A}/me`, userType: 'admin' },
  { name: 'me: no session', actor: 'anon', method: 'GET', path: `${A}/me` },
  { name: 'set-competition: an assigned meet', actor: 'admin', method: 'POST', path: `${A}/set-competition`, userType: 'admin', body: { competitionId: L.COMP } },
  { name: 'set-competition: a meet not assigned', actor: 'admin', method: 'POST', path: `${A}/set-competition`, userType: 'admin', body: { competitionId: L.COMP_A } },
  { name: 'set-competition: not an id', actor: 'admin', method: 'POST', path: `${A}/set-competition`, userType: 'admin', body: { competitionId: 'nope' } },
  { name: 'set-competition: no id', actor: 'admin', method: 'POST', path: `${A}/set-competition`, userType: 'admin', body: {} },
  { name: 'set-competition: a deleted meet', actor: 'admin', method: 'POST', path: `${A}/set-competition`, userType: 'admin', body: { competitionId: L.COMP_DELETED } },
  { name: 'me: admin after set-competition', actor: 'admin', method: 'GET', path: `${A}/me`, userType: 'admin' },
  { name: 'refresh: a copy of the admin jar', actor: 'thief', prep: { copy: 'admin' }, method: 'GET', path: `${A}/me`, userType: 'admin' },
  { name: 'refresh: admin rotates', actor: 'admin', method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  { name: 'refresh: admin rotates again', actor: 'admin', method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  { name: 'refresh: a spent token revokes the family', actor: 'thief', method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  { name: 'refresh: the family is gone', actor: 'admin', method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  { name: 'refresh: v1 path does not get the cookie', actor: 'thief', method: 'POST', path: '/api/v1/auth/refresh', userType: 'admin' },
  { name: 'refresh: no cookie', actor: 'anon', method: 'POST', path: `${A}/refresh` },
  { name: 'refresh: a token nobody issued', actor: 'garbage', prep: { cookie: ['refresh_token_admin', 'f'.repeat(80)] }, method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  { name: 'refresh: expired', actor: 'expired', prep: { cookie: ['refresh_token_admin', '<seed:expired>'] }, method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  { name: 'refresh: thirty days since sign-in', actor: 'old', prep: { cookie: ['refresh_token_admin', '<seed:thirtyDays>'] }, method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  login('super', 'superadmin', { email: 'super@x.test', password: 'Super-Pass-1' }),
  { name: 'me: super admin', actor: 'super', method: 'GET', path: `${A}/me`, userType: 'superadmin' },
  { name: 'set-competition: super admin, any meet', actor: 'super', method: 'POST', path: `${A}/set-competition`, userType: 'superadmin', body: { competitionId: L.COMP_A } },
  { name: 'refresh: super admin session', actor: 'super', method: 'POST', path: `${A}/refresh`, userType: 'superadmin' },
  login('coach', 'coach', { email: 'coach@x.test', password: 'Coach-Pass-1' }),
  { name: 'me: coach', actor: 'coach', method: 'GET', path: `${A}/me`, userType: 'coach' },
  { name: 'set-competition: a coach is not scoped', actor: 'coach', method: 'POST', path: `${A}/set-competition`, userType: 'coach', body: { competitionId: L.COMP_A } },
  login('judge', 'judge', { email: 'judge@x.test', password: 'Judge-Pass-1' }),
  { name: 'me: judge', actor: 'judge', method: 'GET', path: `${A}/me`, userType: 'judge' },
  { name: 'set-competition: judges use their own route', actor: 'judge', method: 'POST', path: `${A}/set-competition`, userType: 'judge', body: { competitionId: L.COMP_A } },
  login('player', 'player', { identifier: 'kid@x.test', password: 'Player-Pass-1' }),
  { name: 'me: player', actor: 'player', method: 'GET', path: `${A}/me`, userType: 'player' },
  { name: 'refresh: a legacy cookie of another role', actor: 'legacy', prep: { cookie: ['refresh_token', '<cookie:judge:refresh_token_judge>'] }, method: 'POST', path: `${A}/refresh`, userType: 'admin' },
  { name: 'logout: copy of the coach session', actor: 'coachcopy', prep: { copy: 'coach' }, method: 'GET', path: `${A}/me`, userType: 'coach' },
  { name: 'logout: coach', actor: 'coach', method: 'POST', path: `${A}/logout`, userType: 'coach' },
  { name: 'logout: the coach jar is empty', actor: 'coach', method: 'GET', path: `${A}/me`, userType: 'coach' },
  { name: 'logout: an old coach access token', actor: 'coachcopy', method: 'GET', path: `${A}/me`, userType: 'coach' },
  { name: 'logout: a coach token issued a minute before the logout', actor: 'oldcoach', prep: { cookie: ['access_token_coach', OLD_COACH_TOKEN] }, method: 'GET', path: `${A}/me`, userType: 'coach' },
  { name: 'logout: an old coach refresh token', actor: 'coachcopy', method: 'POST', path: `${A}/refresh`, userType: 'coach' },
  { name: 'logout: no session', actor: 'anon', method: 'POST', path: `${A}/logout` },
  { name: 'logout: a bearer token, no cookies', actor: 'bearer', bearer: 'player', method: 'POST', path: `${A}/logout` },
  { name: 'logout: admin, no X-User-Type', actor: 'admin', method: 'POST', path: `${A}/logout` },
];

/** A browser's cookie jar: name -> { value, path }; a cleared cookie is dropped. */
class Jar {
  constructor() {
    this.cookies = new Map();
  }

  take(setCookies) {
    for (const c of setCookies) {
      const [pair, ...attrs] = c.split(';').map((x) => x.trim());
      const i = pair.indexOf('=');
      const name = pair.slice(0, i);
      const value = pair.slice(i + 1);
      const p = (attrs.find((a) => /^path=/i.test(a)) || 'Path=/').slice(5);
      const expires = attrs.find((a) => /^expires=/i.test(a));
      if (value === '' || (expires && Date.parse(expires.slice(8)) <= 1000)) this.cookies.delete(name);
      else this.cookies.set(name, { value, path: p });
    }
  }

  header(pathname) {
    const bare = pathname.split('?')[0];
    return [...this.cookies]
      .filter(([, c]) => c.path === '/' || bare === c.path || bare.startsWith(`${c.path}/`))
      .map(([n, c]) => `${n}=${c.value}`)
      .join('; ');
  }
}

async function main() {
  const check = process.argv.includes('--check');
  const mongo = await startMongo({ port: MONGO_PORT, name: 'session' });
  let json;
  try {
    const client = new MongoClient(mongo.uriFor(DB), { directConnection: true });
    await client.connect();
    const db = client.db(DB);
    await db.dropDatabase();
    const node = await startNodeServer({ port: NODE_PORT, mongoUri: mongo.uriFor(DB), mongoPort: mongo.port, clockStart: L.CLOCK, seed: DEFAULT_SEED, name: 'contract-session', env: L.PRODUCTION });
    try {
      const seeded = seed();
      for (const [coll, docs] of Object.entries(seeded)) {
        await db.collection(coll).insertMany(docs.map((d) => BSON.EJSON.parse(JSON.stringify(d), { relaxed: false })));
      }
      const csrf = await L.csrfToken(node.url);
      const masker = L.makeMasker();
      for (const [label, raw] of Object.entries(SEEDED)) masker.known(raw, `seed:${label}`);
      const jars = new Map();
      const tokens = new Map();
      const jarOf = (actor) => {
        if (!jars.has(actor)) {
          const j = new Jar();
          j.cookies.set('csrf-token', { value: encodeURIComponent(csrf.cookie), path: '/' });
          jars.set(actor, j);
        }
        return jars.get(actor);
      };
      const dump = async () => {
        const out = {};
        for (const c of COLLECTIONS) out[c] = (await db.collection(c).find({}).sort({ _id: 1 }).toArray()).map((d) => BSON.EJSON.stringify(d, { relaxed: false }));
        return out;
      };
      let before = await dump();
      const out = [];
      for (const step of STEPS) {
        const jar = jarOf(step.actor);
        if (step.prep?.copy) {
          for (const [n, c] of jarOf(step.prep.copy).cookies) jar.cookies.set(n, { ...c });
        }
        if (step.prep?.cookie) {
          const [n, v] = step.prep.cookie;
          const seededRaw = /^<seed:(\w+)>$/.exec(v);
          const other = /^<cookie:(\w+):(\w+)>$/.exec(v);
          const value = seededRaw ? SEEDED[seededRaw[1]] : other ? jarOf(other[1]).cookies.get(other[2]).value : v;
          jar.cookies.set(n, { value, path: n.startsWith('refresh_token') ? '/api/auth/refresh' : '/' });
        }
        const headers = { Host: L.HOST, 'X-Forwarded-Proto': 'https', Origin: L.ORIGIN, 'X-CSRF-Token': csrf.token };
        const cookie = jar.header(step.path);
        if (cookie) headers.Cookie = cookie;
        if (step.userType) headers['X-User-Type'] = step.userType;
        if (step.bearer) headers.Authorization = `Bearer ${tokens.get(step.bearer)}`;
        if (step.method !== 'GET') headers['Content-Type'] = 'application/json';
        const res = await fetch(`${node.url}${step.path}`, { method: step.method, headers, body: step.method === 'GET' ? undefined : JSON.stringify(step.body || {}) });
        const body = await res.text();
        const setCookie = res.headers.getSetCookie();
        jar.take(setCookie);
        try {
          const t = JSON.parse(body)?.data?.token;
          if (t && /\/login$/.test(step.path)) tokens.set(step.actor, t);
        } catch { /* not JSON */ }
        const kept = {};
        for (const [k, v] of res.headers) if (/^(ratelimit|retry-after|content-type|x-new-token)/i.test(k)) kept[k] = v;
        // logout records its revocation without awaiting it: give the write a moment before reading the database
        if (/\/logout$/.test(step.path)) await new Promise((r) => setTimeout(r, 200));
        const after = await dump();
        const changed = {};
        for (const c of COLLECTIONS) if (JSON.stringify(after[c]) !== JSON.stringify(before[c])) changed[c] = after[c];
        before = after;
        out.push(masker.exchange({ ...step, request: step.method === 'GET' ? null : JSON.stringify(step.body || {}), status: res.status, setCookie, headers: kept, body, db: changed }));
      }
      json = `${JSON.stringify({
        about: 'Generated by tools/node/contract/session.js from Node\'s server in production on a private mongod; do not edit.',
        clock: L.CLOCK,
        origin: L.ORIGIN,
        host: L.HOST,
        seed: seeded,
        seededTokens: SEEDED,
        steps: out,
      }, null, 1)}\n`;
    } finally {
      await node.stop();
      await client.close();
    }
  } finally {
    await mongo.stop();
  }
  if (check) {
    const current = fs.existsSync(OUT) ? fs.readFileSync(OUT, 'utf8') : null;
    if (current !== json) {
      console.error('contract/session.json differs from what Node answers now');
      process.exitCode = 1;
    } else console.log('session: up to date');
  } else {
    fs.writeFileSync(OUT, json);
    console.log(`session: ${JSON.parse(json).steps.length} steps`);
  }
}

main().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
