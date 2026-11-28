#!/usr/bin/env node
'use strict';
/**
 * Coach's-team oracle (identity I6f, K76): Node's real server in production (contract/login.js's settings) answering
 * GET/PUT /api/coaches/player-default-password, GET /api/coaches/co-coaches and
 * POST /api/coaches/co-coaches/:coachId/remove as a main coach and a co-coach use them: contract/coachteam.json.
 *
 * The default player password is stored encrypted (data-encryption.util.js, a fresh IV each time): a stored value is
 * shown as <enc v1>, and the GET that follows shows it decrypted. One coach's seed is encrypted by Node's own util
 * under the twin-run key, so Java must read what Node wrote.
 *
 *   node contract/coachteam.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { requireServer } = require('../lib/server');
const { TWIN_SETTINGS } = require('../twinrun/node-server');

const { encrypt } = requireServer('src/utils/security/data-encryption.util');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'coachteam.json');
const cid = (n) => `64a0000000000000000000c${n}`;
const T1 = '64f0000000000000000000f1';
const T2 = '64f0000000000000000000f2';
const T3 = '64f0000000000000000000f3';
/**
 * Node's own encrypt under the twin-run JWT secret, with its IV pinned (crypto.randomBytes stubbed for this one call)
 * so the seed is the same on every run.
 */
function seededCipher() {
  const crypto = require('node:crypto');
  const config = { get: (k) => (k === 'jwt.secret' ? TWIN_SETTINGS.JWT_SECRET : undefined) };
  const random = crypto.randomBytes;
  crypto.randomBytes = (n) => Buffer.alloc(n, 7);
  try {
    return encrypt('Team-Default-1', config);
  } finally {
    crypto.randomBytes = random;
  }
}

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  const coach = (n, first, extra = {}) => ({
    _id: L.oid(cid(n)), firstName: first, lastName: 'Coach', email: `${first.toLowerCase()}@x.io`, phone: `900000000${n}`,
    password: L.hash(`Coach-Pass-${n}`), isActive: true, ...base, ...extra,
  });
  s.coaches = [
    ...s.coaches,
    coach(2, 'Co'),
    coach(3, 'Enc', { playerDefaultPassword: seededCipher(), playerDefaultPasswordSetAt: L.date(L.NOW - 5e5) }),
    coach(4, 'Dee'),
    coach(6, 'Gone'),
  ];
  s.teams = [
    { _id: L.oid(T1), name: 'Tigers', coach: L.oid(cid(1)), coCoaches: [L.oid(cid(2)), L.oid(cid(4))], isActive: true, ...base },
    { _id: L.oid(T2), name: 'Cubs', coach: L.oid(cid(1)), coCoaches: [], isActive: true, ...base, createdAt: L.date(L.NOW - 1e5) },
    { _id: L.oid(T3), name: 'Old', coach: L.oid(cid(1)), coCoaches: [L.oid(cid(6))], isActive: false, ...base },
  ];
  return s;
}

const DP = '/api/coaches/player-default-password';
const CC = '/api/coaches/co-coaches';
const KEEP = ['cache-control'];
const step = (name, actor, method, p, body) => ({ name, actor, method, path: p, userType: 'coach', keepHeaders: KEEP, ...(body !== undefined ? { body } : {}) });
const signIn = (name, actor, email, password) => ({ name, actor, method: 'POST', path: L.P.coach, body: { email, password } });

const STEPS = [
  // ---- the default player password
  signIn('coach: signs in', 'coach', 'coach@x.test', 'Coach-Pass-1'),
  step('coach: default, set but unreadable', 'coach', 'GET', DP),
  step('coach: weak password', 'coach', 'PUT', DP, { password: 'weak', currentPassword: 'Coach-Pass-1' }),
  step('coach: no current password', 'coach', 'PUT', DP, { password: 'Team-Pass-1' }),
  step('coach: wrong current password', 'coach', 'PUT', DP, { password: 'Team-Pass-1', currentPassword: 'nope' }),
  step('coach: default set', 'coach', 'PUT', DP, { password: ' Team-Pass-1 ', currentPassword: 'Coach-Pass-1' }),
  step('coach: default read back', 'coach', 'GET', DP),
  signIn('co-coach: signs in', 'co', 'co@x.io', 'Coach-Pass-2'),
  step('co-coach: the main coach’s default', 'co', 'GET', DP),
  step('co-coach: their own password does not set it', 'co', 'PUT', DP, { password: 'Team-Pass-2', currentPassword: 'Coach-Pass-2' }),
  step('co-coach: the main coach’s password sets it', 'co', 'PUT', DP, { password: 'Team-Pass-2', currentPassword: 'Coach-Pass-1' }),
  signIn('coach 3: signs in', 'enc', 'enc@x.io', 'Coach-Pass-3'),
  step('coach 3: a default Node encrypted', 'enc', 'GET', DP),
  signIn('coach 4: signs in', 'dee', 'dee@x.io', 'Coach-Pass-4'),
  // coach 4 is a co-coach of Tigers too, so this is the main coach's
  step('coach 4: the main coach’s default', 'dee', 'GET', DP),
  // ---- co-coaches
  step('coach: co-coaches', 'coach', 'GET', CC),
  step('co-coach: co-coaches (read-only)', 'co', 'GET', CC),
  step('co-coach: cannot remove', 'co', 'POST', `${CC}/${cid(4)}/remove`, {}),
  step('coach: not an id', 'coach', 'POST', `${CC}/nope/remove`, {}),
  step('coach: not a co-coach', 'coach', 'POST', `${CC}/${cid(3)}/remove`, {}),
  step('coach: a co-coach of an inactive team', 'coach', 'POST', `${CC}/${cid(6)}/remove`, {}),
  step('coach: removes one, no reason', 'coach', 'POST', `${CC}/${cid(4)}/remove`, { reason: '  ' }),
  step('coach: removes the other, a reason', 'coach', 'POST', `${CC}/${cid(2)}/remove`, { reason: ' Moved away ' }),
  step('former co-coach: no team now', 'co', 'GET', CC),
  step('former co-coach: their own default (none)', 'co', 'GET', DP),
  // ---- other roles
  { name: 'player: signs in', actor: 'player', method: 'POST', path: L.P.player, body: { identifier: 'kid@x.test', password: 'Player-Pass-1' } },
  { name: 'player: a coach route refused', actor: 'player', method: 'GET', path: DP, userType: 'player' },
];

recordSteps({
  label: 'coachteam',
  script: 'coachteam.js',
  out: OUT,
  mongoPort: 27142,
  nodePort: 5127,
  db: 'twin_test_coachteam_e2e',
  collections: ['coaches', 'teams', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
