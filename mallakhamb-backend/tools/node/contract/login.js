#!/usr/bin/env node
'use strict';
/**
 * Login oracle (identity I3, K64): Node's real server in production mode, on a private MongoDB with seeded accounts
 * and a frozen clock, answering the admin, super-admin, coach and player logins: contract/login.json.
 *
 * Each case is one HTTP request as the SPA sends it (Origin, X-Forwarded-Proto https, the CSRF cookie and header from
 * GET /api/csrf-token), and what came back: status, the Set-Cookie headers, the rate-limit headers, the body, and the
 * account and refresh-token collections that changed. Two runs: the production defaults (account lockout off, D6),
 * then ACCOUNT_RATE_LIMIT_ENABLED=true for the lockout sequences.
 *
 * Masked by class (the same values on every run, so --check holds): refresh tokens <refresh#n> and their stored hash
 * <sha256(refresh#n)> (the oracle checks the hash), token families <uuid#n>, CSRF tokens, correlation ids, and the
 * ObjectIds Node generated <oid#n> (the seeded ids all start with 64). JWTs are kept: with the clock frozen they are a
 * function of their claims and the secret (TWIN_SETTINGS), so Java must produce the same bytes.
 *
 *   node contract/login.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { MongoClient, BSON } = require('mongodb');
const { startMongo } = require('../lib/mongo');
const { requireServer } = require('../lib/server');
const { startNodeServer, DEFAULT_SEED } = require('../twinrun/node-server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'login.json');
const MONGO_PORT = 27127;
const NODE_PORT = 5120;
const DB = 'twin_test_login_e2e';
const CLOCK = '2026-12-28T09:30:00.000Z';
const ORIGIN = 'https://app.twinrun.test';
const HOST = 'api.twinrun.test';
const PRODUCTION = { NODE_ENV: 'production', CORS_ORIGINS: ORIGIN, CLIENT_URL: ORIGIN, FRONTEND_URL: ORIGIN, PRODUCTION_URL: ORIGIN, CSRF_ENABLED: 'true', RATE_LIMIT_ENABLED: 'false', ENABLE_API_DOCS: 'false', ENABLE_DEBUG_ROUTES: 'false', TWINRUN_CLOCK_FROZEN: 'true' };
const COLLECTIONS = ['admins', 'coaches', 'players', 'judges', 'refreshtokens'];

const bcrypt = requireServer('node_modules/bcryptjs');
const SALT = '$2a$04$loginoracleloginoracleu';
const hash = (p) => bcrypt.hashSync(p, SALT);
const NOW = Date.parse(CLOCK);
const oid = (hex) => ({ $oid: hex });
const date = (ms) => ({ $date: { $numberLong: String(ms) } });
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const COMP_DELETED = '64c0000000000000000000cd';
const J1 = '64a0000000000000000000b1';
const J2 = '64a0000000000000000000b2';
const J3 = '64a0000000000000000000b3';
const J4 = '64a0000000000000000000b4';
const J5 = '64a0000000000000000000b5';

/** The seeded accounts, as EJSON (stored key order is the seed's, as an old document's would be). */
function accounts() {
  const base = { createdAt: date(NOW - 864e5), updatedAt: date(NOW - 864e5), __v: 0 };
  return {
    admins: [
      { _id: oid('64a0000000000000000000a1'), name: 'Ada Admin', email: 'admin@x.test', password: hash('Admin-Pass-1'), role: 'admin', isActive: true, competitions: [oid(COMP)], loginAttempts: 2, lockUntil: null, ...base },
      { _id: oid('64a0000000000000000000a2'), name: 'Sam Super', email: 'super@x.test', password: hash('Super-Pass-1'), role: 'superadmin', isActive: true, competitions: [], ...base },
      { _id: oid('64a0000000000000000000a3'), name: 'Ina Inactive', email: 'inactive@x.test', password: hash('Admin-Pass-1'), role: 'admin', isActive: false, competitions: [], ...base },
      { _id: oid('64a0000000000000000000a4'), name: 'Lou Locked', email: 'lockme@x.test', password: hash('Lock-Pass-1'), role: 'admin', isActive: true, competitions: [], ...base },
      { _id: oid('64a0000000000000000000a5'), name: 'Old Lock', email: 'oldlock@x.test', password: hash('Old-Pass-1'), role: 'admin', isActive: true, competitions: [], loginAttempts: 5, lockUntil: date(NOW + 10 * 60000), ...base },
    ],
    coaches: [
      { _id: oid('64a0000000000000000000c1'), firstName: 'Cy', lastName: 'Coach', email: 'coach@x.test', phone: '9000000001', password: hash('Coach-Pass-1'), isActive: true, playerDefaultPassword: 'enc:secret', playerDefaultPasswordSetAt: date(NOW - 1e6), resetPasswordToken: 'r', resetPasswordExpires: date(NOW), ...base },
    ],
    players: [
      { _id: oid('64a0000000000000000000d1'), firstName: 'Pia', lastName: 'One', loginId: 'pia.one.010110', emailType: 'self', email: 'kid@x.test', password: hash('Player-Pass-1'), gender: 'Female', isActive: true, levelTeams: [], ...base },
      { _id: oid('64a0000000000000000000d2'), firstName: 'Pat', lastName: 'Two', loginId: 'pat.two.020210', emailType: 'guardian', email: 'kid@x.test', password: hash('Player-Pass-2'), gender: 'Male', isActive: true, levelTeams: [], ...base },
    ],
    // judge accounts (JudgeAccount, collection judges)
    judges: [
      { _id: oid(J1), firstName: 'Jo', lastName: 'Judge', email: 'judge@x.test', phone: '9000000009', password: hash('Judge-Pass-1'), stateUnit: 'MH', certificationLevel: 'National', isActive: true, loginAttempts: 1, resetPasswordToken: 'r', ...base },
      { _id: oid(J2), firstName: 'Nia', email: 'nopanel@x.test', password: hash('Judge-Pass-2'), isActive: true, ...base },
      { _id: oid(J3), firstName: 'Ivo', lastName: 'Idle', email: 'idle@x.test', password: hash('Judge-Pass-3'), isActive: false, ...base },
      { _id: oid(J4), firstName: 'Pen', lastName: 'Ding', email: 'nopass@x.test', isActive: true, ...base },
      { _id: oid(J5), firstName: 'Del', lastName: 'Eted', email: 'deleted@x.test', password: hash('Judge-Pass-5'), isActive: true, ...base },
    ],
    // panel seats (Judge, collection judgeassignments), in the order the season would have created them
    judgeassignments: [
      { _id: oid('64e0000000000000000000e1'), judgeAccount: oid(J1), competition: oid(COMP_A), competitionTypes: ['competition_1', 'competition_3'], gender: 'Male', ageGroup: 'Under14', apparatus: 'pole', judgeNo: 1, judgeType: 'Senior Judge', isActive: true, ...base },
      { _id: oid('64e0000000000000000000e2'), judgeAccount: oid(J1), competition: oid(COMP_B), competitionTypes: [], gender: 'Female', ageGroup: 'Under12', apparatus: null, judgeNo: 2, judgeType: 'Judge 2', isActive: true, ...base },
      { _id: oid('64e0000000000000000000e3'), judgeAccount: oid(J1), competition: oid(COMP_A), competitionTypes: ['competition_1'], gender: 'Female', ageGroup: 'Under16', judgeNo: 0, judgeType: 'Scorer', ...base },
      { _id: oid('64e0000000000000000000e4'), judgeAccount: oid(J1), competition: oid(COMP_C), gender: 'Male', ageGroup: 'Under10', judgeNo: 3, judgeType: 'Judge 3', isActive: false, ...base },
      { _id: oid('64e0000000000000000000e5'), judgeAccount: oid(J5), competition: oid(COMP_DELETED), gender: 'Male', ageGroup: 'Under14', judgeNo: 4, judgeType: 'Judge 4', isActive: true, ...base },
      { _id: oid('64e0000000000000000000e6'), judgeAccount: oid(J5), competition: oid(COMP_B), gender: 'Male', ageGroup: 'Under14', judgeNo: 1, judgeType: 'Judge 1', isActive: true, ...base },
    ],
    competitions: [
      { _id: oid(COMP_B), name: 'State Open', level: 'state', place: 'Pune', year: 2026, startDate: date(NOW + 864e5), endDate: date(NOW + 2 * 864e5), status: 'upcoming', apparatusConfig: { pole: true }, ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }], customAgeGroups: [], registeredTeams: [{ team: oid('64f0000000000000000000f1') }], description: 'not selected', isDeleted: false, ...base },
      { _id: oid(COMP_A), name: 'National Cup', level: 'national', place: 'Ujjain', startDate: date(NOW), endDate: date(NOW + 864e5), status: 'ongoing', apparatusByGender: { Male: ['pole', 'rope'] }, ageGroups: [], lateFee: 100, ...base },
      { _id: oid(COMP_DELETED), name: 'Gone', level: 'district', place: 'Nowhere', status: 'upcoming', isDeleted: true, ...base },
    ],
  };
}

const P = { admin: '/api/admin/login', superadmin: '/api/superadmin/login', coach: '/api/coaches/login', player: '/api/players/login', judge: '/api/judge/login' };

/** The production-default run: every path through authenticationService.login and the validators. */
const CASES = [
  ['admin: success (stale counter cleared)', P.admin, { email: 'admin@x.test', password: 'Admin-Pass-1' }],
  ['admin: v1 path, email normalised', P.admin.replace('/api/', '/api/v1/'), { email: '  ADMIN@X.test ', password: 'Admin-Pass-1' }],
  ['admin: wrong password', P.admin, { email: 'admin@x.test', password: 'wrong' }],
  ['admin: unknown account', P.admin, { email: 'nobody@x.test', password: 'whatever' }],
  ['admin: inactive', P.admin, { email: 'inactive@x.test', password: 'Admin-Pass-1' }],
  ['admin: inactive, wrong password', P.admin, { email: 'inactive@x.test', password: 'wrong' }],
  ['admin: no fields', P.admin, {}],
  ['admin: email a number', P.admin, { email: 5, password: 'Admin-Pass-1' }],
  ['admin: email an array', P.admin, { email: ['admin@x.test'], password: 'Admin-Pass-1' }],
  ['admin: unknown account, password a number', P.admin, { email: 'nobody@x.test', password: 123 }],
  ['admin: known account, password a number', P.admin, { email: 'admin@x.test', password: 123 }],
  ['admin: password with spaces is not trimmed', P.admin, { email: 'admin@x.test', password: ' Admin-Pass-1 ' }],
  ['admin: html in the email is not stripped', P.admin, { email: '<b>admin@x.test</b>', password: 'Admin-Pass-1' }],
  ['admin: locked counter ignored while lockout is off', P.admin, { email: 'oldlock@x.test', password: 'Old-Pass-1' }],
  ['admin: a super admin signs in at the admin door', P.admin, { email: 'super@x.test', password: 'Super-Pass-1' }],
  ['superadmin: success', P.superadmin, { email: 'super@x.test', password: 'Super-Pass-1' }],
  ['superadmin: an admin is not a super admin', P.superadmin, { email: 'admin@x.test', password: 'Admin-Pass-1' }],
  ['superadmin: wrong password', P.superadmin, { email: 'super@x.test', password: 'nope' }],
  ['coach: success (sensitive fields stripped)', P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' }],
  ['coach: no fields', P.coach, {}],
  ['coach: not an email', P.coach, { email: 'coach', password: 'x' }],
  ['coach: empty password', P.coach, { email: 'coach@x.test', password: '' }],
  ['coach: upper-case email passes isEmail and is lower-cased', P.coach, { email: 'COACH@X.TEST', password: 'Coach-Pass-1' }],
  ['coach: email an array of one', P.coach, { email: ['coach@x.test'], password: 'Coach-Pass-1' }],
  ['coach: email an empty array', P.coach, { email: [], password: 'Coach-Pass-1' }],
  ['coach: email a number', P.coach, { email: 7, password: 'Coach-Pass-1' }],
  ['coach: email an object', P.coach, { email: { a: 1 }, password: 'Coach-Pass-1' }],
  ['coach: password an array', P.coach, { email: 'coach@x.test', password: ['Coach-Pass-1'] }],
  ['coach: password false', P.coach, { email: 'coach@x.test', password: false }],
  ['coach: one-letter TLD', P.coach, { email: 'a@b.c', password: 'x' }],
  ['coach: numeric TLD', P.coach, { email: 'a@b.12', password: 'x' }],
  ['coach: underscore in the domain', P.coach, { email: 'a@b_c.com', password: 'x' }],
  ['coach: quoted local part', P.coach, { email: '"a b"@x.test', password: 'x' }],
  ['coach: unicode local part', P.coach, { email: 'जय@x.test', password: 'x' }],
  ['coach: display name refused', P.coach, { email: 'Cy <coach@x.test>', password: 'x' }],
  ['coach: 65-character local part', P.coach, { email: `${'a'.repeat(65)}@x.test`, password: 'x' }],
  ['coach: dots', P.coach, { email: 'a..b@x.test', password: 'x' }],
  ['coach: hyphen-edged label', P.coach, { email: 'a@-x.test', password: 'x' }],
  ['coach: full-width character in the domain', P.coach, { email: 'a@ｘ.test', password: 'x' }],
  ['coach: IP domain refused', P.coach, { email: 'a@[127.0.0.1]', password: 'x' }],
  ['coach: whitespace around the address', P.coach, { email: ' coach@x.test ', password: 'Coach-Pass-1' }],
  ['coach: lone surrogate in the email', P.coach, { email: '\udc00a@x.test', password: 'x' }],
  ['player: by own email', P.player, { identifier: 'kid@x.test', password: 'Player-Pass-1' }],
  ['player: email field, no identifier', P.player, { email: 'KID@x.test', password: 'Player-Pass-1' }],
  ['player: by Player ID, mixed case and spaces', P.player, { identifier: '  Pat.Two.020210 ', password: 'Player-Pass-2' }],
  ['player: a guardian address is not an account', P.player, { identifier: 'kid@x.test', password: 'Player-Pass-2' }],
  ['player: password trimmed by the validator', P.player, { identifier: 'pia.one.010110', password: '  Player-Pass-1  ' }],
  ['player: no fields', P.player, {}],
  ['player: identifier a number', P.player, { identifier: 42, password: 'x' }],
  ['player: identifier an array', P.player, { identifier: ['pia.one.010110'], password: 'x' }],
  ['player: identifier not a Player ID', P.player, { identifier: 'pia one', password: 'x' }],
  ['player: identifier a loose email', P.player, { identifier: 'a@b', password: 'x' }],
  ['player: identifier too long', P.player, { identifier: `${'a'.repeat(250)}@x.test`, password: 'x' }],
  ['player: password a number', P.player, { identifier: 'pia.one.010110', password: 12 }],
  ['player: identifier wins over email', P.player, { identifier: 'pat.two.020210', email: 'kid@x.test', password: 'Player-Pass-2' }],
  ['player: wrong password', P.player, { identifier: 'pia.one.010110', password: 'nope' }],
  // loginJudge (judge.service.js loginJudge): assignments, the active competition, the competitions list
  ['judge: success (seats in two meets, an inactive seat skipped)', P.judge, { email: 'judge@x.test', password: 'Judge-Pass-1' }],
  ['judge: v1 path, username field', P.judge.replace('/api/', '/api/v1/'), { username: '  JUDGE@x.test ', password: 'Judge-Pass-1' }],
  ['judge: email wins over username', P.judge, { email: 'nopanel@x.test', username: 'judge@x.test', password: 'Judge-Pass-2' }],
  ['judge: no assignments, no last name', P.judge, { email: 'nopanel@x.test', password: 'Judge-Pass-2' }],
  ['judge: the first seat is in a deleted meet', P.judge, { email: 'deleted@x.test', password: 'Judge-Pass-5' }],
  ['judge: wrong password', P.judge, { email: 'judge@x.test', password: 'nope' }],
  ['judge: unknown account', P.judge, { email: 'stranger@x.test', password: 'whatever' }],
  ['judge: inactive', P.judge, { email: 'idle@x.test', password: 'Judge-Pass-3' }],
  ['judge: account without a password', P.judge, { email: 'nopass@x.test', password: 'anything' }],
  ['judge: password trimmed by the validator', P.judge, { email: 'judge@x.test', password: '  Judge-Pass-1 ' }],
  ['judge: password a number becomes text', P.judge, { email: 'judge@x.test', password: 5 }],
  ['judge: password an array', P.judge, { email: 'judge@x.test', password: ['Judge-Pass-1'] }],
  ['judge: unknown account, password an array', P.judge, { email: 'stranger@x.test', password: ['x'] }],
  ['judge: email an array', P.judge, { email: ['judge@x.test'], password: 'Judge-Pass-1' }],
  ['judge: email a number', P.judge, { email: 7, password: 'x' }],
  ['judge: email an object', P.judge, { email: { a: 1 }, password: 'x' }],
  ['judge: not an email', P.judge, { email: 'judge', password: 'x' }],
  ['judge: no fields', P.judge, {}],
  ['judge: empty email, username used', P.judge, { email: '', username: 'judge@x.test', password: 'Judge-Pass-1' }],
];

/** The lockout run (ACCOUNT_RATE_LIMIT_ENABLED=true): five strikes, then refused, a stale lock, and the limiter. */
const LOCKOUT_CASES = [
  ...[1, 2, 3, 4, 5].map((n) => [`lockout: wrong password ${n}`, P.admin, { email: 'lockme@x.test', password: `wrong-${n}` }]),
  ['lockout: right password while locked', P.admin, { email: 'lockme@x.test', password: 'Lock-Pass-1' }],
  ['lockout: a stored lock is honoured', P.admin, { email: 'oldlock@x.test', password: 'Old-Pass-1' }],
  ['lockout: success clears a stale counter', P.admin, { email: 'admin@x.test', password: 'Admin-Pass-1' }],
  ['lockout: a player strike', P.player, { identifier: 'pia.one.010110', password: 'nope' }],
  ['lockout: unknown account', P.admin, { email: 'nobody@x.test', password: 'whatever' }],
  ['lockout: a judge strike', P.judge, { email: 'judge@x.test', password: 'nope' }],
  ['lockout: a judge success clears the counter', P.judge, { email: 'judge@x.test', password: 'Judge-Pass-1' }],
];

/** One request as the SPA makes it. */
async function send(url, csrf, pathname, body) {
  const res = await fetch(`${url}${pathname}`, {
    method: 'POST',
    headers: { Host: HOST, 'X-Forwarded-Proto': 'https', Origin: ORIGIN, 'Content-Type': 'application/json', 'X-CSRF-Token': csrf.token, Cookie: `csrf-token=${csrf.cookie}` },
    body: JSON.stringify(body),
  });
  const text = await res.text();
  const headers = {};
  for (const [k, v] of res.headers) if (/^(ratelimit|retry-after|content-type)/i.test(k)) headers[k] = v;
  return { status: res.status, setCookie: res.headers.getSetCookie(), headers, body: text };
}

async function csrfToken(url) {
  const res = await fetch(`${url}/api/csrf-token`, { headers: { Host: HOST, 'X-Forwarded-Proto': 'https', Origin: ORIGIN } });
  const cookie = res.headers.getSetCookie().find((c) => c.startsWith('csrf-token='));
  const body = await res.json();
  return { token: body.csrfToken || body.data?.csrfToken, cookie: decodeURIComponent(cookie.split(';')[0].slice('csrf-token='.length)) };
}

async function dump(db) {
  const out = {};
  for (const c of COLLECTIONS) {
    const docs = await db.collection(c).find({}).sort({ _id: 1 }).toArray();
    out[c] = docs.map((d) => BSON.EJSON.stringify(d, { relaxed: false }));
  }
  return out;
}

async function run(mongo, env, cases, masker) {
  const client = new MongoClient(mongo.uriFor(DB), { directConnection: true });
  await client.connect();
  const db = client.db(DB);
  await db.dropDatabase();
  const node = await startNodeServer({ port: NODE_PORT, mongoUri: mongo.uriFor(DB), mongoPort: mongo.port, clockStart: CLOCK, seed: DEFAULT_SEED, name: 'contract-login', env: { ...PRODUCTION, ...env } });
  try {
    // Accounts go in after Node's own startup (migrations, indexes), as rows an older Node left behind.
    for (const [coll, docs] of Object.entries(accounts())) {
      await db.collection(coll).insertMany(docs.map((d) => BSON.EJSON.parse(JSON.stringify(d), { relaxed: false })));
    }
    const csrf = await csrfToken(node.url);
    let before = await dump(db);
    const out = [];
    for (const [name, pathname, body] of cases) {
      const reply = await send(node.url, csrf, pathname, body);
      const after = await dump(db);
      const changed = {};
      for (const c of COLLECTIONS) if (JSON.stringify(after[c]) !== JSON.stringify(before[c])) changed[c] = after[c];
      before = after;
      out.push(masker.exchange({ name, path: pathname, request: JSON.stringify(body), ...reply, db: changed }));
    }
    return { seed: accounts(), csrfRequest: '/api/csrf-token', cases: out };
  } finally {
    await node.stop();
    await client.close();
  }
}

/** Volatile values, masked by class; refresh tokens checked against their stored hash first. */
function makeMasker() {
  const refresh = new Map();
  const hashes = new Map();
  const uuids = new Map();
  const oids = new Map();
  const batches = new Map();
  const codes = new Map(); // a recovered six-digit code -> its label, for a reply that shows it once
  const name = (map, key, label) => {
    if (!map.has(key)) map.set(key, `<${label}#${map.size + 1}>`);
    return map.get(key);
  };
  const text = (s) => s
    // a password the model's save hook hashed (cost 12, a random salt); the seeds' own hashes are cost 4 or 10
    .replace(/\$2[aby]\$12\$[./A-Za-z0-9]{53}/g, '<bcrypt12>')
    .replace(/[0-9a-f]{64}\.[0-9a-z]+\.[A-Za-z0-9_-]{43}/g, '<csrf>')
    .replace(/"correlationId":"[^"]*"/g, '"correlationId":"<correlation>"')
    // accounts-admin.service.js's temporary password, shown once (ten characters, random)
    .replace(/"temporaryPassword":"[A-Za-z0-9]{10}"/g, '"temporaryPassword":"<temp>"')
    // data-encryption.util.js's v1:iv:tag:body (a fresh IV each time)
    .replace(/v1:[A-Za-z0-9+/]+=*:[A-Za-z0-9+/]+=*:[A-Za-z0-9+/]*=*/g, '<enc v1>')
    // certificate-mail.service.js's batch id: six random bytes in hex
    .replace(/"batch":"([0-9a-f]{12})"/g, (m, b) => `"batch":"${name(batches, b, 'batch')}"`)
    .replace(/"code":"(\d{6})"/g, (m, c) => (codes.has(c) ? `"code":"<${codes.get(c)}>"` : m))
    // a recovered code in an email's text (the e2e outbox)
    .replace(/\b(\d{6})\b/g, (m, c) => (codes.has(c) ? `<${codes.get(c)}>` : m))
    .replace(/\b[0-9a-f]{80}\b/g, (t) => name(refresh, t, 'refresh'))
    .replace(/\b[0-9a-f]{64}\b/g, (h) => (hashes.has(h) ? hashes.get(h) : h))
    .replace(/\b[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\b/g, (u) => name(uuids, u, 'uuid'))
    .replace(/\{"\$oid":"([0-9a-f]{24})"\}/g, (m, id) => (id.startsWith('64') ? m : `{"$oid":"${name(oids, id, 'oid')}"}`))
    .replace(/"([0-9a-f]{24})"/g, (m, id) => (id.startsWith('64') || !oids.has(id) ? m : `"${oids.get(id)}"`))
    // an id a reply made, inside a message: "Certificate with id '<id>' not found"
    .replace(/'([0-9a-f]{24})'/g, (m, id) => (id.startsWith('64') || !oids.has(id) ? m : `'${oids.get(id)}'`))
    // a token for an account the run created: its userId is a generated id, so its claims are shown, id masked
    .replace(/eyJ[\w-]+\.(eyJ[\w-]+)\.[\w-]+/g, (t, payload) => {
      const claims = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
      if (typeof claims.userId !== 'string' || claims.userId.startsWith('64')) return t;
      // key=value pairs, no quotes: the token sits inside JSON strings
      const shown = { ...claims, userId: name(oids, claims.userId, 'oid') };
      return `<jwt ${Object.entries(shown).map(([k, v]) => `${k}=${v}`).join(',')}>`;
    });
  return {
    /** A stored hash whose input the oracle recovered (a reset code): shown as <sha256(label)>. */
    knownHash(h, label, code) {
      hashes.set(h, `<sha256(${label})>`);
      if (code) codes.set(code, label);
    },
    /** A raw refresh token the oracle seeded (sent in a request cookie, never set by a reply). */
    known(raw, label) {
      refresh.set(raw, `<${label}>`);
      hashes.set(crypto.createHash('sha256').update(raw).digest('hex'), `<sha256(${label})>`);
    },
    exchange(e) {
      // learn this reply's refresh tokens first, so their hashes in the database are recognised
      for (const c of e.setCookie) {
        const m = /^refresh_token(?:_[a-z]+)?=([0-9a-f]{80});/.exec(c);
        if (m) {
          const label = name(refresh, m[1], 'refresh');
          hashes.set(crypto.createHash('sha256').update(m[1]).digest('hex'), `<sha256(${label.slice(1, -1)})>`);
        }
      }
      const db = Object.fromEntries(Object.entries(e.db).map(([c, docs]) => [c, docs.map(text)]));
      for (const docs of Object.values(e.db)) for (const d of docs) for (const m of d.matchAll(/"tokenHash":"([0-9a-f]{64})"/g)) {
        if (!hashes.has(m[1])) throw new Error('a stored tokenHash matches no refresh cookie');
      }
      // a request path that names an id an earlier reply made (a template just uploaded) shows the label it has there
      const path = typeof e.path === 'string' ? e.path.replace(/[0-9a-f]{24}/g, (id) => (id.startsWith('64') || !oids.has(id) ? id : oids.get(id))) : e.path;
      return { ...e, ...(path === undefined ? {} : { path }), setCookie: e.setCookie.map(text), body: text(e.body), db };
    },
  };
}

async function main() {
  const check = process.argv.includes('--check');
  const mongo = await startMongo({ port: MONGO_PORT, name: 'login' });
  let json;
  try {
    // a masker per run: each run is a fresh server and database, and Java replays each on its own
    const defaults = await run(mongo, {}, CASES, makeMasker());
    const lockout = await run(mongo, { ACCOUNT_RATE_LIMIT_ENABLED: 'true' }, LOCKOUT_CASES, makeMasker());
    json = `${JSON.stringify({
      about: 'Generated by tools/node/contract/login.js from Node\'s server in production on a private mongod; do not edit.',
      clock: CLOCK,
      origin: ORIGIN,
      host: HOST,
      runs: [{ env: {}, ...defaults }, { env: { ACCOUNT_RATE_LIMIT_ENABLED: 'true' }, ...lockout }],
    }, null, 1)}\n`;
  } finally {
    await mongo.stop();
  }
  if (check) {
    const current = fs.existsSync(OUT) ? fs.readFileSync(OUT, 'utf8') : null;
    if (current !== json) {
      console.error('contract/login.json differs from what Node answers now');
      process.exitCode = 1;
    } else console.log('login: up to date');
  } else {
    fs.writeFileSync(OUT, json);
    const j = JSON.parse(json);
    console.log(`login: ${j.runs.map((r) => r.cases.length).join(' + ')} cases`);
  }
}

if (require.main === module) {
  main().catch((e) => {
    console.error(e);
    process.exitCode = 1;
  });
}

// contract/session.js builds on the same server, seeds and masking.
module.exports = { accounts, makeMasker, csrfToken, CLOCK, ORIGIN, HOST, PRODUCTION, NOW, oid, date, hash, COMP, COMP_A, COMP_DELETED, P };
