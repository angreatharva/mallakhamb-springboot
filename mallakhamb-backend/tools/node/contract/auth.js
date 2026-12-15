#!/usr/bin/env node
'use strict';
/**
 * Authentication oracle (K56): Node's own TokenService, cookie.util, `authenticate` middleware and role guards, run
 * in-process with stub repositories and a pinned clock, for Java's JwtCodec, TokenService, AccessTokens,
 * Authenticator and AccessMatrix: contract/auth.json.
 *
 * JWT_SECRET is a fixed test value (never a real one). No database: the user repositories are stubs, and only
 * admin, superadmin and player sessions go through the middleware (coach and judge sessions read their team and
 * panel seats from the database; those lookups belong to their modules).
 *
 *   node contract/auth.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const { requireServer } = require('../lib/server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'auth.json');
const SECRET = 'contract-only-not-a-secret-0123456789abcdef0123456789abcdef';
const NOW = 1798000000000; // pinned Date.now
const NOW_S = Math.floor(NOW / 1000);

const realNow = Date.now;
Date.now = () => NOW;
process.env.NODE_ENV = 'production';

const jwt = requireServer('node_modules/jsonwebtoken');
const TokenService = requireServer('src/services/auth/token.service.js');
const cookieUtil = requireServer('src/utils/security/cookie.util.js');
const invalidation = requireServer('src/utils/security/token-invalidation.util.js');
const auth = requireServer('src/middleware/auth.middleware.js', { allowMongoose: true });
const { createUserRepositoryResolver } = requireServer('src/utils/auth/user-repository-resolver.js');

const quiet = { debug() {}, info() {}, warn() {}, error() {} };
const config = (expiresIn = '24h') => ({ get: (k) => ({ 'jwt.secret': SECRET, 'jwt.expiresIn': expiresIn, 'server.nodeEnv': 'production' })[k] });
const tokens = new TokenService(config(), quiet, null);

const b64 = (s) => Buffer.from(s).toString('base64url');
const hmac = (input, secret = SECRET, alg = 'sha256') => crypto.createHmac(alg, secret).update(input).digest('base64url');
const raw = (header, payload, secret = SECRET, alg = 'sha256') => {
  const h = typeof header === 'string' ? header : b64(JSON.stringify(header));
  const p = typeof payload === 'string' ? payload : b64(JSON.stringify(payload));
  return `${h}.${p}.${hmac(`${h}.${p}`, secret, alg)}`;
};
const HS = { alg: 'HS256', typ: 'JWT' };

function verifyCases() {
  const ok = { userId: 'u1', userType: 'admin', iat: NOW_S - 10, exp: NOW_S + 100 };
  const good = raw(HS, ok);
  const [h, p, s] = good.split('.');
  const cases = [
    ['good', good], ['expired', raw(HS, { ...ok, exp: NOW_S })], ['expires-next-second', raw(HS, { ...ok, exp: NOW_S + 1 })],
    ['bad-signature', `${h}.${p}.${s.slice(0, -2)}AA`], ['other-secret', raw(HS, ok, 'another-secret-another-secret-0000')],
    ['expired-and-bad-signature', raw(HS, { ...ok, exp: NOW_S - 5 }, 'x')], ['no-signature', `${h}.${p}.`], ['two-parts', `${h}.${p}`], ['four-parts', `${good}.x`],
    ['empty', ''], ['garbage', 'not-a-jwt'], ['alg-none', `${b64(JSON.stringify({ alg: 'none', typ: 'JWT' }))}.${p}.`],
    ['alg-hs512', raw({ alg: 'HS512', typ: 'JWT' }, ok, SECRET, 'sha512')], ['alg-missing', raw({ typ: 'JWT' }, ok)], ['header-not-json', raw('bm90LWpzb24', ok)],
    ['header-null', raw(b64('null'), ok)], ['header-number', raw(b64('5'), ok)], ['payload-not-json', raw(HS, b64('not json'))],
    ['payload-not-json-no-typ', raw({ alg: 'HS256' }, b64('plain text'))], ['payload-array', raw(HS, b64('[1,2]'))], ['no-exp', raw(HS, { userId: 'u1', userType: 'admin' })],
    ['exp-string', raw(HS, { ...ok, exp: String(NOW_S + 100) })], ['nbf-future', raw(HS, { ...ok, nbf: NOW_S + 5 })], ['nbf-now', raw(HS, { ...ok, nbf: NOW_S })],
    ['nbf-string', raw(HS, { ...ok, nbf: 'soon' })], ['padded-signature', `${good}=`], ['base64-signature', `${h}.${p}.${s.replace(/-/g, '+').replace(/_/g, '/')}`],
    ['plus-in-payload', `${h}.${p.replace(/-/g, '+')}.${hmac(`${h}.${p.replace(/-/g, '+')}`)}`], ['spaces', ` ${good}`], ['unicode-claims', raw(HS, { ...ok, userId: 'ü😀' })],
    ['typ-missing', raw({ alg: 'HS256' }, ok)], ['exp-float', raw(HS, { ...ok, exp: NOW_S + 0.5 })], ['iat-only', raw(HS, { userId: 'u1', iat: NOW_S })],
  ];
  return cases.map(([name, token]) => {
    try {
      return { name, token, decoded: tokens.verifyToken(token) };
    } catch (e) {
      return { name, token, message: e.message, code: e.code || null };
    }
  });
}

function generateCases() {
  const out = [];
  for (const expiresIn of ['24h', '15m', '7d', '3600', '1.5h', '2 days', ' 1h']) {
    const svc = new TokenService(config(expiresIn), quiet, null);
    let token = null;
    try { token = svc.generateToken('64b000000000000000000001', 'admin'); } catch (e) { token = `throws: ${e.message}`; }
    out.push({ expiresIn, args: ['64b000000000000000000001', 'admin', null, {}], token });
  }
  const args = [
    ['64b000000000000000000002', 'player', null, {}], ['64b000000000000000000003', 'superadmin', '64c000000000000000000009', {}],
    ['64b000000000000000000004', 'judge', '64c000000000000000000009', { issuedAt: NOW_S - 50, authTime: NOW_S - 99 }],
    ['64b000000000000000000005', 'coach', null, { authTime: NOW_S - 7 }], ['64b000000000000000000006', 'admin', '', { issuedAt: 0 }],
  ];
  for (const a of args) out.push({ expiresIn: '24h', args: a, token: tokens.generateToken(...a) });
  return out;
}

function rotateCases() {
  const H12 = 12 * 3600;
  const D30 = 30 * 24 * 3600;
  return [
    { iat: NOW_S - H12 + 1 }, { iat: NOW_S - H12 }, { iat: NOW_S - H12, auth_time: NOW_S - D30 + 1 }, { iat: NOW_S - H12, auth_time: NOW_S - D30 },
    { iat: NOW_S - D30 - 5 }, { iat: 0 }, {}, { iat: NOW_S - H12 - 1, competitionId: '64c000000000000000000009', auth_time: NOW_S - H12 - 100 },
  ].map((claims) => {
    const decoded = { userId: '64b000000000000000000001', userType: 'admin', ...claims };
    return { decoded, token: tokens.rotateTokenIfNeeded(decoded) };
  });
}

function cookieCases() {
  const admin = jwt.sign({ userId: 'a', userType: 'admin' }, SECRET);
  const coach = jwt.sign({ userId: 'c', userType: 'coach' }, SECRET);
  const legacyCoach = coach;
  const jars = [
    [{}, {}, '/api/admin/dashboard'], [{ access_token_admin: admin }, {}, '/api/admin/dashboard'], [{ access_token_admin: admin }, {}, '/api/players/profile'],
    [{ access_token_admin: admin }, {}, '/api/auth/me'], [{ access_token_admin: admin, access_token_coach: coach }, {}, '/api/auth/me'],
    [{ access_token_admin: admin, access_token_coach: coach }, { 'x-user-type': 'coach' }, '/api/auth/me'], [{ access_token_admin: admin }, { 'x-user-type': ' ADMIN ' }, '/api/x'],
    [{ access_token_admin: admin }, { 'x-user-type': 'nobody' }, '/api/admin'], [{ access_token: legacyCoach }, {}, '/api/admin/dashboard'],
    [{ access_token: admin }, {}, '/api/admin/dashboard'], [{ access_token: admin }, {}, '/api/x'], [{ access_token_coach: coach, access_token: admin }, {}, '/api/x'],
    [{ access_token: 'not.a.jwt' }, {}, '/api/coaches/me'], [{ access_token_coach: coach }, {}, '/api/coach/x'], [{ access_token_coach: coach }, {}, '/api/coaches?x=1'],
    [{ access_token_judge: 'j' }, {}, '/api/judges'], [{ access_token_player: 'p' }, {}, '/api/player/x'], [{ access_token_player: 'p' }, {}, '/api/playersx'],
    [{ access_token_superadmin: 's' }, {}, '/api/superadmin'], [{ access_token_admin: '' }, {}, '/api/admin'],
  ];
  return jars.map(([cookies, headers, url]) => {
    const req = { cookies, headers, originalUrl: url };
    return { cookies, headers, url, role: cookieUtil.requestRole(req), access: cookieUtil.readAccessCookie(req), refresh: cookieUtil.readRefreshCookie(req) };
  });
}

const USERS = {
  admin: { '64b000000000000000000001': { _id: '64b000000000000000000001', isActive: true, role: 'admin' }, '64b00000000000000000000a': { _id: '64b00000000000000000000a', isActive: false } },
  superadmin: { '64b000000000000000000003': { _id: '64b000000000000000000003', role: 'superadmin' } },
  player: { '64b000000000000000000002': { _id: '64b000000000000000000002' } },
};

async function middlewareCases() {
  // Node's own resolver (an unknown user type throws: a 500) over stub repositories; superadmins are admin documents.
  const repo = (docs) => ({ findById: async (id) => (docs[id] ? { ...docs[id] } : null) });
  const resolver = createUserRepositoryResolver({
    playerRepository: repo(USERS.player),
    coachRepository: repo({}),
    adminRepository: repo({ ...USERS.admin, ...USERS.superadmin }),
  });
  const container = {
    resolve(name) {
      if (name === 'tokenService') return tokens;
      if (name === 'logger') return quiet;
      if (name === 'config') return config();
      if (name === 'authenticationService') return resolver;
      if (name === 'judgeRepository') return null;
      throw new Error(`no ${name}`);
    },
  };
  const mw = auth.createAuthMiddleware(container);
  const sign = (claims) => jwt.sign(claims, SECRET);
  const admin = sign({ userId: '64b000000000000000000001', userType: 'admin', auth_time: NOW_S - 5 });
  const admin2 = sign({ userId: '64b00000000000000000000b', userType: 'admin' });
  const old = jwt.sign({ userId: '64b000000000000000000001', userType: 'admin', iat: NOW_S - 13 * 3600, auth_time: NOW_S - 13 * 3600 }, SECRET);
  const player = sign({ userId: '64b000000000000000000002', userType: 'player', competitionId: '64c000000000000000000009' });
  const superadmin = sign({ userId: '64b000000000000000000003', userType: 'superadmin' });
  const loggedOut = jwt.sign({ userId: '64b000000000000000000002', userType: 'player', iat: NOW_S - 100 }, SECRET);
  const afterLogout = jwt.sign({ userId: '64b000000000000000000002', userType: 'player', iat: NOW_S - 10 }, SECRET);
  invalidation.recordLogout('64b000000000000000000002'); // logout at NOW - 0
  invalidation.clearAllLogoutRecords();
  // a logout 50 s before now: tokens issued earlier are dead, later ones live
  const real = Date.now; Date.now = () => NOW - 50000; invalidation.recordLogout('64b000000000000000000002'); Date.now = real;

  const cases = [
    ['no-token', {}, {}], ['bearer', { authorization: `Bearer ${admin}` }, {}], ['bearer-lowercase', { authorization: `bearer ${admin}` }, {}],
    ['bearer-twice', { authorization: `Bearer Bearer ${admin}` }, {}], ['cookie', {}, { access_token_admin: admin }],
    ['cookie-beats-bearer', { authorization: `Bearer ${player}` }, { access_token_admin: admin }],
    ['cookie-and-bearer-same-user', { authorization: `Bearer ${old}` }, { access_token_admin: admin }],
    ['cookie-and-bad-bearer', { authorization: 'Bearer junk' }, { access_token_admin: admin }],
    ['cookie-and-other-admin-bearer', { authorization: `Bearer ${admin2}` }, { access_token_admin: admin }],
    ['invalid', { authorization: 'Bearer junk' }, {}], ['expired', { authorization: `Bearer ${jwt.sign({ userId: 'x', userType: 'admin', exp: NOW_S - 1 }, SECRET)}` }, {}],
    ['user-not-found', { authorization: `Bearer ${admin2}` }, {}], ['inactive', { authorization: `Bearer ${sign({ userId: '64b00000000000000000000a', userType: 'admin' })}` }, {}],
    ['unknown-type', { authorization: `Bearer ${sign({ userId: '64b000000000000000000001', userType: 'nobody' })}` }, {}],
    ['logged-out', { authorization: `Bearer ${loggedOut}` }, {}], ['issued-after-logout', { authorization: `Bearer ${afterLogout}` }, {}],
    ['player-with-competition', { authorization: `Bearer ${player}` }, {}], ['superadmin', { authorization: `Bearer ${superadmin}` }, {}],
    ['rotates', { authorization: `Bearer ${old}` }, {}], ['empty-bearer', { authorization: 'Bearer ' }, {}],
    ['no-user-type', { authorization: `Bearer ${sign({ userId: '64b000000000000000000001' })}` }, {}],
    ['judge-without-repository', { authorization: `Bearer ${sign({ userId: '64b000000000000000000001', userType: 'judge' })}` }, {}],
    ['payload-string', { authorization: `Bearer ${raw({ alg: 'HS256' }, b64('plain'))}` }, {}],
    ['cookie-object', {}, { access_token_admin: { a: 1 } }],
  ];
  const out = [];
  for (const [name, headers, cookies] of cases) {
    const req = { headers: { ...headers }, cookies, originalUrl: '/api/admin/x', path: '/api/admin/x', method: 'GET', ip: '127.0.0.1', header: (n) => req.headers[n.toLowerCase()] };
    const res = {
      headers: {}, cookies: [], statusCode: 200,
      setHeader(k, v) { this.headers[k] = v; },
      cookie(n, v, o) { this.cookies.push([n, v, o]); },
      status(c) { this.statusCode = c; return this; },
      json(b) { this.body = JSON.stringify(b); },
    };
    // setAccessTokenCookie calls res.cookie; record what it would set
    let passed = false;
    await mw(req, res, () => { passed = true; });
    const outcome = passed
      ? { next: true, user: JSON.parse(JSON.stringify(req.user)), userType: req.userType, authTime: req.authTime ?? null, newToken: res.headers['X-New-Token'] || null,
          cookie: res.cookies.map(([n, v, o]) => ({ name: n, value: v, options: o })) }
      : { status: res.statusCode, body: res.body };
    out.push({ name, headers, cookies, outcome });
  }
  return out;
}

function guardCases() {
  const reqs = [
    ['none', null, null, null], ['admin', 'admin', {}, null], ['superadmin', 'superadmin', {}, null], ['admin-role-superadmin', 'admin', { role: 'superadmin' }, null],
    ['player-role-admin', 'player', { role: 'admin' }, null], ['coach', 'coach', {}, null], ['judge', 'judge', {}, []],
    ['judge-scorer', 'judge', {}, [{ judgeType: 'Scorer' }]], ['judge-senior', 'judge', {}, [{ judgeType: 'Senior Judge' }]], ['judge-other', 'judge', {}, [{ judgeType: 'Judge 1' }]],
    ['user-no-type', null, {}, null],
  ];
  const guards = {
    requireAdmin: auth.requireAdmin, requireSuperAdmin: auth.requireSuperAdmin, requireCoach: auth.requireCoach, requirePlayer: auth.requirePlayer,
    requireJudge: auth.requireJudge, requireAdminOrScorer: auth.requireAdminOrScorer, requireSequenceManager: auth.requireSequenceManager,
    requireJudgeAdminSuperadmin: auth.requireRole('judge', 'admin', 'superadmin'),
  };
  const out = [];
  for (const [who, userType, user, assignments] of reqs) {
    for (const [guard, fn] of Object.entries(guards)) {
      const req = { user, userType, judgeAssignments: assignments };
      let result = null;
      const res = { status(c) { this.c = c; return this; }, json(b) { result = { status: this.c, body: JSON.stringify(b) }; } };
      fn(req, res, () => { result = { next: true }; });
      out.push({ who, userType, user, assignments, guard, outcome: result });
    }
  }
  return out;
}

async function build() {
  return {
    about: 'Generated by tools/node/contract/auth.js from Node (TokenService, cookie.util, auth.middleware.js) with a pinned clock; do not edit.',
    jwtSecret: SECRET,
    now: NOW,
    verify: verifyCases(),
    generate: generateCases(),
    rotate: rotateCases(),
    cookies: cookieCases(),
    middleware: await middlewareCases(),
    guards: guardCases(),
  };
}

if (require.main === module) {
  build().then((json) => {
    Date.now = realNow;
    const text = `${JSON.stringify(json, null, 1)}\n`;
    if (process.argv.includes('--check')) {
      if (fs.readFileSync(OUT, 'utf8') !== text) { console.error('contract/auth.json differs from what Node answers now'); process.exitCode = 1; } else console.log('auth: up to date');
    } else {
      fs.writeFileSync(OUT, text);
      console.log(`auth: ${json.verify.length} verify, ${json.generate.length} generate, ${json.middleware.length} middleware, ${json.guards.length} guard vectors`);
    }
    setTimeout(() => process.exit(process.exitCode || 0), 10);
  }).catch((e) => { console.error(e); process.exit(1); });
}
module.exports = { build };
