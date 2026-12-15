#!/usr/bin/env node
'use strict';
/**
 * Account-request oracle (identity I6e, K75): Node's real server in production (contract/login.js's settings) answering
 * the coach's and the super admin's side of requests from players with no email: GET /api/coaches/account-requests,
 * POST /api/coaches/account-requests/:requestId/approve|reject, and the same under /api/superadmin. A password reset
 * approved here is then used at POST /api/auth/reset-password-coach. contract/requests.json.
 *
 * The code an approval shows once is recovered from the request's stored hash and shown as <code#n> (browser-steps.js).
 *
 *   node contract/requests.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'requests.json');
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const C3 = '64a0000000000000000000c3';
const T1 = '64f0000000000000000000f1';
const T2 = '64f0000000000000000000f2';
const pid = (n) => `64a${'0'.repeat(19)}e${n}`;
const rid = (n) => `64d00000000000000000a00${n}`;
const MIN = 60000;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.coaches = [
    ...s.coaches,
    { _id: L.oid(C2), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base },
    { _id: L.oid(C3), firstName: 'Ot', lastName: 'Her', email: 'other@x.io', phone: '9000000003', password: L.hash('Coach-Pass-3'), isActive: true, ...base },
  ];
  s.teams = [
    { _id: L.oid(T1), name: 'Tigers', coach: L.oid(C1), coCoaches: [L.oid(C2)], isActive: true, ...base },
    { _id: L.oid(T2), name: 'Lions', coach: L.oid(C3), coCoaches: [], isActive: true, ...base },
  ];
  const player = (n, first, team, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Kid', loginId: `${first.toLowerCase()}.kid.0${n}0110`, emailType: 'none', gender: 'Male',
    ...(team ? { team: L.oid(team) } : {}), password: L.hash('Player-Pass-9'), isActive: true, levelTeams: [], ...base, ...extra,
  });
  s.players = [
    ...s.players,
    player(1, 'Ari', T1),
    player(2, 'Bo', T1, { guardian: { name: 'Ma', relation: 'Mother', phone: '9000000111' } }),
    player(3, 'Cal', T2),
    player(4, 'Dev', null),
    player(5, 'Eli', T1, { registeredByCoach: L.oid(C1) }),
    player(6, 'Fay', T1),
    player(7, 'Gus', T1),
    player(8, 'Hal', null, { guardian: { name: 'Pa', relation: 'Coach', phone: '9000000222' } }),
    player(9, 'Ivy', T1),
  ];
  const request = (n, user, kind, status, extra = {}) => ({
    _id: L.oid(rid(n)), kind, userType: 'player', user: L.oid(pid(user)), status, newEmail: null, newEmailType: null, codeHash: null, codeExpiresAt: null,
    attempts: 0, verifiedAt: null, decidedBy: { user: null, userType: null }, decidedAt: null, expiresAt: L.date(L.NOW + 36e5),
    ...base, createdAt: L.date(L.NOW - (100 - n) * MIN), ...extra,
  });
  s.accountrequests = [
    request(1, 1, 'password-reset', 'awaiting-coach'),
    request(2, 2, 'email-change', 'awaiting-coach', { newEmail: 'bo.home@x.io', newEmailType: 'guardian', verifiedAt: L.date(L.NOW - MIN) }),
    request(3, 3, 'password-reset', 'awaiting-coach'),
    request(4, 4, 'password-reset', 'awaiting-coach'),
    request(5, 5, 'password-reset', 'awaiting-coach'),
    request(6, 6, 'password-reset', 'awaiting-coach', { expiresAt: L.date(L.NOW - 1000) }),
    request(7, 7, 'email-change', 'awaiting-coach', { newEmail: 'kid@x.test', newEmailType: 'self', verifiedAt: L.date(L.NOW - MIN) }),
    request(8, 8, 'password-reset', 'awaiting-coach'),
    request(9, 9, 'email-change', 'approved', { newEmail: 'ivy@x.io', newEmailType: 'self' }),
  ];
  return s;
}

const CR = '/api/coaches/account-requests';
const SR = '/api/superadmin/account-requests';
const get = (name, actor, p, userType) => ({ name, actor, method: 'GET', path: p, userType });
const post = (name, actor, p, userType, body) => ({ name, actor, method: 'POST', path: p, userType, ...(body ? { body } : {}) });

const STEPS = [
  // ---- the coach: their teams' requests, and the checks on a decision
  post('coach: signs in', 'coach', L.P.coach, undefined, { email: 'coach@x.test', password: 'Coach-Pass-1' }),
  get('coach: list', 'coach', CR, 'coach'),
  post('coach: not an id', 'coach', `${CR}/nope/approve`, 'coach'),
  post('coach: a 12-character id', 'coach', `${CR}/abcdefghijkl/approve`, 'coach'),
  post('coach: no such request', 'coach', `${CR}/64d0000000000000000000ff/approve`, 'coach'),
  post('coach: another coach’s player', 'coach', `${CR}/${rid(3)}/approve`, 'coach'),
  post('coach: a lapsed request', 'coach', `${CR}/${rid(6)}/approve`, 'coach'),
  post('coach: a reset approved, the code shown', 'coach', `${CR}/${rid(1)}/approve`, 'coach'),
  get('coach: list, the reset approved', 'coach', CR, 'coach'),
  post('coach: approved again, a new code', 'coach', `${CR}/${rid(1)}/approve`, 'coach'),
  post('player: the first code no longer works', 'anon', '/api/auth/reset-password-coach', undefined, { identifier: 'ari.kid.010110', code: '<code#1>', password: 'Ari-Reset-1' }),
  post('player: resets with the new code', 'anon', '/api/auth/reset-password-coach', undefined, { identifier: 'ari.kid.010110', code: '<code#2>', password: 'Ari-Reset-1' }),
  post('coach: a guardian address added', 'coach', `${CR}/${rid(2)}/approve`, 'coach'),
  post('coach: an address that is taken', 'coach', `${CR}/${rid(7)}/approve`, 'coach'),
  post('coach: an email change with nothing left to approve', 'coach', `${CR}/${rid(9)}/approve`, 'coach'),
  post('coach: a coach-registered player’s reset turned down', 'coach', `${CR}/${rid(5)}/reject`, 'coach'),
  post('coach: the turned-down request', 'coach', `${CR}/${rid(5)}/approve`, 'coach'),
  // ---- a co-coach decides as the team's main coach
  post('co-coach: signs in', 'co', L.P.coach, undefined, { email: 'co@x.io', password: 'Coach-Pass-2' }),
  get('co-coach: list (the main coach’s)', 'co', CR, 'coach'),
  post('co-coach: turns one down', 'co', `${CR}/${rid(7)}/reject`, 'coach'),
  // ---- the super admin: everything except coach-registered players
  post('super admin: signs in', 'super', L.P.superadmin, undefined, { email: 'super@x.test', password: 'Super-Pass-1' }),
  get('super admin: list', 'super', SR, 'superadmin'),
  post('super admin: a coach-registered player (guardian is the coach)', 'super', `${SR}/${rid(8)}/approve`, 'superadmin'),
  post('super admin: a player on no team', 'super', `${SR}/${rid(4)}/approve`, 'superadmin'),
  post('super admin: turns one down', 'super', `${SR}/${rid(3)}/reject`, 'superadmin'),
  post('super admin: the turned-down request', 'super', `${SR}/${rid(3)}/reject`, 'superadmin'),
  post('super admin: not an id', 'super', `${SR}/nope/reject`, 'superadmin'),
  // ---- other roles
  post('admin: signs in', 'admin', L.P.admin, undefined, { email: 'admin@x.test', password: 'Admin-Pass-1' }),
  get('admin: the super-admin list refused', 'admin', SR, 'admin'),
  get('anonymous: the coach list refused', 'anon', CR, undefined),
];

recordSteps({
  label: 'requests',
  script: 'requests.js',
  out: OUT,
  mongoPort: 27140,
  nodePort: 5126,
  db: 'twin_test_requests_e2e',
  collections: ['coaches', 'players', 'accountrequests', 'auditlogs', 'refreshtokens', 'sessionrevocations'],
  seed: seed(),
  steps: STEPS,
  // the audit log and a reset's logout are written without being awaited by the reply
  settle: (s) => (s.method === 'POST' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
