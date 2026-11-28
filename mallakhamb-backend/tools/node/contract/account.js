#!/usr/bin/env node
'use strict';
/**
 * Own-account oracle (identity I6b, K72): Node's real server in production (contract/login.js's settings) answering
 * the profile and account routes as each role's browser uses them: GET /api/coaches/profile, /api/players/profile,
 * /api/judge/profile, /api/coaches/status, /api/auth/me/account; PUT /api/judge/profile, /api/auth/me,
 * /api/auth/me/password, /api/judge/profile/password: contract/account.json.
 *
 * Seeds add a team (its main coach, and a co-coach who works as them), a competition the team and a player are
 * registered in (the player profile's age group comes from it), and an open email-change request.
 *
 *   node contract/account.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'account.json');
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const C3 = '64a0000000000000000000c3';
const P1 = '64a0000000000000000000d1';
const TEAM = '64f0000000000000000000f1';
const COMP_B = '64c0000000000000000000cb';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.coaches = [
    ...s.coaches.map((c) => ({ ...c, team: L.oid(TEAM) })),
    { _id: L.oid(C2), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base },
    { _id: L.oid(C3), firstName: 'Solo', lastName: 'Coach', email: 'solo@x.io', phone: '9000000003', password: L.hash('Coach-Pass-3'), isActive: true, ...base },
  ];
  s.players = s.players.map((p) => (p._id.$oid === P1 ? { ...p, team: L.oid(TEAM), dateOfBirth: L.date(Date.parse('2014-06-15')) } : p));
  s.judges = [...s.judges, { _id: L.oid('64a0000000000000000000b7'), firstName: 'Jay', lastName: 'Io', email: 'jay@x.io', password: L.hash('Judge-Pass-7'), isActive: true, ...base }];
  s.teams = [{ _id: L.oid(TEAM), name: 'Tigers', coach: L.oid(C1), coCoaches: [L.oid(C2)], description: 'x', isActive: true, ...base }];
  s.competitions = s.competitions.map((c) => (c._id.$oid === COMP_B
    ? { ...c, registeredTeams: [{ team: L.oid(TEAM), coach: L.oid(C1), isActive: true, players: [{ player: L.oid(P1), ageGroup: 'Under12' }] }] }
    : c));
  s.accountrequests = [{ _id: L.oid('64d00000000000000000a001'), kind: 'email-change', user: L.oid(P1), userType: 'player', status: 'awaiting-code', newEmail: 'pia.new@x.io', newEmailType: 'self', codeHash: 'h', expiresAt: L.date(L.NOW + 36e5), ...base }];
  return s;
}

const A = '/api/auth';
const step = (name, actor, method, p, body, userType) => ({ name, actor, method, path: p, ...(body !== undefined ? { body } : {}), ...(userType ? { userType } : {}) });

const STEPS = [
  step('coach: signs in', 'coach', 'POST', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' }),
  step('coach: profile, the team populated', 'coach', 'GET', '/api/coaches/profile', undefined, 'coach'),
  step('coach: status, team registered', 'coach', 'GET', '/api/coaches/status', undefined, 'coach'),
  step('coach: own account', 'coach', 'GET', `${A}/me/account`, undefined, 'coach'),
  step('coach: edit, only allowed fields kept', 'coach', 'PUT', `${A}/me`, { firstName: ' Cyrus ', lastName: '<i>Coach</i>', phone: '+91 90000 00009', email: 'steal@x.io', isActive: false, team: null }, 'coach'),
  step('coach: phone too short', 'coach', 'PUT', `${A}/me`, { phone: '123' }, 'coach'),
  step('coach: empty edit', 'coach', 'PUT', `${A}/me`, {}, 'coach'),
  step('coach: wrong current password', 'coach', 'PUT', `${A}/me/password`, { currentPassword: 'nope', newPassword: 'Coach-Pass-5' }, 'coach'),
  step('coach: weak new password', 'coach', 'PUT', `${A}/me/password`, { currentPassword: 'Coach-Pass-1', newPassword: 'weak' }, 'coach'),
  step('coach: same password', 'coach', 'PUT', `${A}/me/password`, { currentPassword: 'Coach-Pass-1', newPassword: 'Coach-Pass-1' }, 'coach'),
  step('coach: password changed', 'coach', 'PUT', `${A}/me/password`, { currentPassword: 'Coach-Pass-1', newPassword: 'Coach-Pass-5' }, 'coach'),
  step('coach: signs in with the new password', 'coach2', 'POST', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-5' }),
  step('co-coach: signs in', 'co', 'POST', L.P.coach, { email: 'co@x.io', password: 'Coach-Pass-2' }),
  step('co-coach: status is the main coach’s', 'co', 'GET', '/api/coaches/status', undefined, 'coach'),
  step('co-coach: profile', 'co', 'GET', '/api/coaches/profile', undefined, 'coach'),
  step('co-coach: password changed (an address the schema accepts)', 'co', 'PUT', `${A}/me/password`, { currentPassword: 'Coach-Pass-2', newPassword: 'Coach-Pass-6' }, 'coach'),
  step('co-coach: the old session is over', 'co', 'GET', `${A}/me/account`, undefined, 'coach'),
  step('co-coach: signs in with the new password', 'co2', 'POST', L.P.coach, { email: 'co@x.io', password: 'Coach-Pass-6' }),
  step('solo coach: signs in', 'solo', 'POST', L.P.coach, { email: 'solo@x.io', password: 'Coach-Pass-3' }),
  step('solo coach: status, no team', 'solo', 'GET', '/api/coaches/status', undefined, 'coach'),
  step('player: signs in', 'player', 'POST', L.P.player, { identifier: 'kid@x.test', password: 'Player-Pass-1' }),
  step('player: profile, age group from the competition', 'player', 'GET', '/api/players/profile', undefined, 'player'),
  step('player: own account, pending email change', 'player', 'GET', `${A}/me/account`, undefined, 'player'),
  step('player: birthday locked once on a team', 'player', 'PUT', `${A}/me`, { dateOfBirth: '2013-01-01', gender: 'Male', stateUnit: ' MH ', guardian: { name: 'Ma', phone: '9000000111' } }, 'player'),
  step('player: guardian not an object', 'player', 'PUT', `${A}/me`, { guardian: 'mum' }, 'player'),
  step('player: bad date and gender', 'player', 'PUT', `${A}/me`, { dateOfBirth: 'soon', gender: 'x' }, 'player'),
  step('guardian player: signs in', 'pat', 'POST', L.P.player, { identifier: 'pat.two.020210', password: 'Player-Pass-2' }),
  step('guardian player: the guardian cannot be removed', 'pat', 'PUT', `${A}/me`, { guardian: { name: '', phone: '' } }, 'player'),
  step('guardian player: birthday before a team', 'pat', 'PUT', `${A}/me`, { dateOfBirth: '2010-02-20', gender: 'Female', guardian: { name: 'Pa', relation: 'Father', phone: '9000000222' } }, 'player'),
  step('judge: signs in', 'judge', 'POST', L.P.judge, { email: 'judge@x.test', password: 'Judge-Pass-1' }),
  step('judge: profile with seats', 'judge', 'GET', '/api/judge/profile', undefined, 'judge'),
  step('judge: profile edit', 'judge', 'PUT', '/api/judge/profile', { firstName: 'Joanna', lastName: '', phone: '9000000444', certificationLevel: 'International', email: 'other@x.io', photo: 'data:image/png;base64,AAAA' }, 'judge'),
  step('judge: profile edit refused', 'judge', 'PUT', '/api/judge/profile', { firstName: 'J', certificationLevel: 'Gold', photo: 'http://x' }, 'judge'),
  step('judge: wrong current password', 'judge', 'PUT', '/api/judge/profile/password', { currentPassword: 'nope', newPassword: 'Judge-Pass-5' }, 'judge'),
  step('judge: same password', 'judge', 'PUT', '/api/judge/profile/password', { currentPassword: 'Judge-Pass-1', newPassword: 'Judge-Pass-1' }, 'judge'),
  step('judge: password changed', 'judge', 'PUT', '/api/judge/profile/password', { currentPassword: 'Judge-Pass-1', newPassword: 'Judge-Pass-5' }, 'judge'),
  step('judge: own account', 'judge', 'GET', `${A}/me/account`, undefined, 'judge'),
  step('judge (.io): signs in', 'jay', 'POST', L.P.judge, { email: 'jay@x.io', password: 'Judge-Pass-7' }),
  step('judge (.io): profile, no seats', 'jay', 'GET', '/api/judge/profile', undefined, 'judge'),
  step('judge (.io): password changed', 'jay', 'PUT', '/api/judge/profile/password', { currentPassword: 'Judge-Pass-7', newPassword: 'Judge-Pass-8' }, 'judge'),
  step('judge (.io): signs in with the new password', 'jay2', 'POST', L.P.judge, { email: 'jay@x.io', password: 'Judge-Pass-8' }),
  step('admin: signs in', 'admin', 'POST', L.P.admin, { email: 'admin@x.test', password: 'Admin-Pass-1' }),
  step('admin: edit the name', 'admin', 'PUT', `${A}/me`, { name: ' Ada  <b>Lovelace</b> ', firstName: 'ignored' }, 'admin'),
  step('admin: a coach route refused', 'admin', 'GET', '/api/coaches/profile', undefined, 'admin'),
  step('admin: password changed, account route', 'admin', 'PUT', `${A}/me/password`, { currentPassword: 'Admin-Pass-1', newPassword: 'Admin-Pass-5' }, 'admin'),
];

recordSteps({
  label: 'account',
  script: 'account.js',
  out: OUT,
  mongoPort: 27134,
  nodePort: 5123,
  db: 'twin_test_account_e2e',
  collections: ['admins', 'coaches', 'players', 'judges', 'refreshtokens', 'sessionrevocations'],
  seed: seed(),
  steps: STEPS,
  // a password change records the logout without awaiting it
  settle: (s) => (/password$/.test(s.path) ? 200 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
