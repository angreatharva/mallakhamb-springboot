#!/usr/bin/env node
'use strict';
/**
 * Super-admin account tools oracle (identity I6g-2, K78): Node's real server in production (contract/login.js's
 * settings) answering GET /api/superadmin/accounts (search), GET/PUT /api/superadmin/accounts/:type/:accountId and
 * POST .../reset-password, .../sign-out, .../active: contract/accounts.json.
 *
 * Player 4 has squad entries in four meets (K85): one in a bracket their age no longer allows, one already scored,
 * one in a custom group, one in a deleted meet; a new date of birth and fixAgeGroups move what may be moved. The
 * temporary password a reset shows once is masked <temp>.
 *
 *   node contract/accounts.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'accounts.json');
const S = '/api/superadmin/accounts';
const C2 = '64a0000000000000000000c2';
const P3 = '64a0000000000000000000d3';
const J7 = '64a0000000000000000000b7';
const P4 = '64a0000000000000000000d4';
const M = (n) => `64a0000000000000000000e${n}`;
const T = (n) => `64a0000000000000000000f${n}`;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.coaches = [...s.coaches, { _id: L.oid(C2), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base }];
  s.players = [...s.players, {
    _id: L.oid(P3), firstName: 'Raj', lastName: 'Rao', loginId: 'raj.rao.040312', emailType: 'self', email: 'raj@x.io', gender: 'Male',
    dateOfBirth: L.date(Date.parse('2012-03-04')), password: L.hash('Player-Pass-3'), isActive: true, levelTeams: [], ...base,
  }];
  s.judges = [...s.judges, { _id: L.oid(J7), firstName: 'Jay', lastName: 'Io', email: 'jay@x.io', password: L.hash('Judge-Pass-7'), isActive: true, ...base }];
  s.players = [...s.players, {
    _id: L.oid(P4), firstName: 'Sai', lastName: 'Das', loginId: 'sai.das.040312', emailType: 'self', email: 'sai@x.io', gender: 'Male',
    dateOfBirth: L.date(Date.parse('2014-03-04')), password: L.hash('Player-Pass-4'), isActive: true, levelTeams: [], ...base,
  }];
  const entry = (player, ageGroup) => ({ player: L.oid(player), gender: 'Male', ageGroup });
  const group = (g) => (typeof g === 'string' ? { gender: 'Male', ageGroup: g } : g);
  const meet = (n, name, level, ageGroups, registeredTeams, more = {}) => ({
    _id: L.oid(M(n)), name, level, place: 'Pune', year: 2027, startDate: L.date(Date.parse('2027-01-20')), endDate: L.date(Date.parse('2027-01-21')),
    playerFee: 0, status: 'upcoming', ageGroups: ageGroups.map(group), customAgeGroups: [],
    registeredTeams: registeredTeams.map(([team, players]) => ({ team: L.oid(T(team)), coach: L.oid('64a0000000000000000000c1'), players })),
    isDeleted: false, ...base, ...more,
  });
  s.competitions = [
    // two brackets the age allows: the lower is suggested; team 1's entry (Above 18, allowed) is not touched
    meet(1, 'District Open', 'district', ['Under10', 'Under14', 'Above18', 'CustomOpen'], [[1, [entry(P3, 'Under14'), entry(P4, 'Above18')]], [2, [entry(P3, 'Under14'), entry(P4, 'Under10')]]],
      { customAgeGroups: [{ key: 'CustomOpen', label: 'Open', minAge: 18, maxAge: null }] }),
    // a bracket the age allows, scored: suggested, never moved
    meet(2, 'State Cup', 'state', ['Under10', 'Above18'], [[2, [entry(P4, 'Under10')]]]),
    // the women's Under 14 is not the men's: Above 18 is suggested
    meet(5, 'Zonal Meet', 'state', [{ gender: 'Female', ageGroup: 'Under14' }, 'Above18'], [[2, [entry(P4, 'Under10')]]]),
    meet(3, 'Club Teens', 'district', ['CustomTeens'], [[2, [entry(P4, 'CustomTeens')]]], { customAgeGroups: [{ key: 'CustomTeens', label: 'Teens', minAge: 10, maxAge: 15 }] }),
    meet(4, 'Old Meet', 'national', ['Under10'], [[2, [entry(P4, 'Under10')]]], { isDeleted: true }),
  ];
  s.scores = [{ _id: L.oid('64a0000000000000000000a9'), competition: L.oid(M(2)), teamId: L.oid(T(2)), gender: 'Male', ageGroup: 'Under10',
    competitionType: 'competition_1', playerScores: [{ playerId: L.oid(P4), playerName: 'Sai Das' }], ...base }];
  return s;
}

const st = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const R = 'A correction';

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach 2: signs in', actor: 'co', method: 'POST', path: L.P.coach, body: { email: 'co@x.io', password: 'Coach-Pass-2' } },
  // ---- search
  st('search: one character', 'GET', `${S}?q=a`),
  st('search: an unknown type', 'GET', `${S}?q=co&type=bogus`),
  st('search: a first and last name', 'GET', `${S}?q=raj%20rao`),
  st('search: by address, coaches only', 'GET', `${S}?q=x.io&type=coach`),
  st('search: across every type', 'GET', `${S}?q=co`),
  st('search: a Player ID', 'GET', `${S}?q=pia.one`),
  // ---- one account
  st('get: an unknown type', 'GET', `${S}/team/${C2}`),
  st('get: not an id', 'GET', `${S}/coach/nope`),
  st('get: no such player', 'GET', `${S}/player/64a00000000000000000d0ff`),
  st('get: no such judge account', 'GET', `${S}/judge/64a00000000000000000b0ff`),
  st('get: a coach', 'GET', `${S}/coach/${C2}`),
  st('get: a player with no entries', 'GET', `${S}/player/${P3}`),
  st('get: a player with squad entries', 'GET', `${S}/player/${P4}`),
  st('get: an admin', 'GET', `${S}/admin/64a0000000000000000000a1`),
  // ---- edits
  st('update: no reason', 'PUT', `${S}/coach/${C2}`, { firstName: 'Cyrus' }),
  st('update: nothing to change', 'PUT', `${S}/coach/${C2}`, { reason: R, isActive: false }),
  st('update: a Player ID for a coach', 'PUT', `${S}/coach/${C2}`, { reason: R, regenerateLoginId: true }),
  st('update: a coach', 'PUT', `${S}/coach/${C2}`, { firstName: ' Cyrus ', phone: '9000000099', reason: '  Spelling of the name  ', password: 'ignored' }),
  st('update: a coach on a .test address (F43)', 'PUT', `${S}/coach/64a0000000000000000000c1`, { lastName: 'Coachman', reason: R }),
  st('update: a player, new name and Player ID', 'PUT', `${S}/player/${P3}`, { firstName: 'Raju', regenerateLoginId: true, reason: R }),
  st('update: a player, a bad date of birth', 'PUT', `${S}/player/${P3}`, { dateOfBirth: 'soon', reason: R }),
  st('update: a player, no email now', 'PUT', `${S}/player/${P3}`, { emailType: 'none', guardian: { name: 'Ma', email: 'MA@x.io', phone: '9000000333', relation: 'x' }, reason: R }),
  st('update: a player, a new date of birth, entries left', 'PUT', `${S}/player/${P4}`, { dateOfBirth: '2008-05-06', reason: R }),
  st('update: a player, age groups fixed', 'PUT', `${S}/player/${P4}`, { lastName: 'Dass', fixAgeGroups: true, reason: 'Birth certificate' }),
  st('update: a player, nothing left to move', 'PUT', `${S}/player/${P4}`, { lastName: 'Das', fixAgeGroups: true, reason: R }),
  st('update: a judge account', 'PUT', `${S}/judge/${J7}`, { lastName: 'Ion', email: ' JAY.ION@x.io ', reason: R }),
  st('update: an admin', 'PUT', `${S}/admin/64a0000000000000000000a1`, { name: 'Ada Lovelace', role: 'admin', reason: R }),
  // ---- password, sessions, active
  st('reset password: no reason', 'POST', `${S}/coach/${C2}/reset-password`, {}),
  st('reset password: a coach', 'POST', `${S}/coach/${C2}/reset-password`, { reason: 'Locked out' }),
  { name: 'coach 2: the old session is gone', actor: 'co', method: 'POST', path: '/api/auth/refresh', userType: 'coach' },
  st('reset password: the Super Admin themself', 'POST', `${S}/admin/64a0000000000000000000a2/reset-password`, { reason: 'My own' }),
  st('sign out: a judge account', 'POST', `${S}/judge/${J7}/sign-out`, { reason: 'Lost phone' }),
  st('active: a coach deactivated', 'POST', `${S}/coach/${C2}/active`, { isActive: false, reason: R }),
  st('active: the Super Admin deactivated', 'POST', `${S}/admin/64a0000000000000000000a2/active`, { isActive: false, reason: R }),
  st('active: a player deactivated', 'POST', `${S}/player/${P3}/active`, { isActive: false, reason: 'Left the sport' }),
  st('active: deactivated again', 'POST', `${S}/player/${P3}/active`, { isActive: 'false', reason: R }),
  st('active: reactivated', 'POST', `${S}/player/${P3}/active`, { isActive: 'true', reason: R }),
  st('active: no reason', 'POST', `${S}/judge/${J7}/active`, { isActive: false }),
];

recordSteps({
  label: 'accounts',
  script: 'accounts.js',
  out: OUT,
  mongoPort: 27146,
  nodePort: 5129,
  db: 'twin_test_accounts_e2e',
  collections: ['admins', 'coaches', 'players', 'judges', 'auditlogs', 'refreshtokens', 'sessionrevocations', 'competitions', 'scores'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
