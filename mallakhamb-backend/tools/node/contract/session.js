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
const path = require('node:path');
const crypto = require('node:crypto');
const { TWIN_SETTINGS } = require('../twinrun/node-server');
const { recordSteps } = require('./browser-steps');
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

// logout records its revocation without awaiting it: give the write a moment before reading the database
recordSteps({
  label: 'session',
  script: 'session.js',
  out: OUT,
  mongoPort: MONGO_PORT,
  nodePort: NODE_PORT,
  db: DB,
  collections: COLLECTIONS,
  seed: seed(),
  seeded: SEEDED,
  steps: STEPS,
  settle: (step) => (/\/logout$/.test(step.path) ? 200 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
