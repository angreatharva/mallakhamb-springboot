#!/usr/bin/env node
'use strict';
/**
 * Entries admin oracle (Stage 4 wave 4b, registration R3d): Node's real server in production (contract/login.js's
 * settings) answering the Super Admin's /api/superadmin/fix/entries routes: the teams entered in a meet, one team's
 * entry, adding / changing / removing an athlete (COP age rule and squad size, each overridable), the status
 * correction (a reopened paid team keeps its players as paid) and money recorded by hand: contract/entriesadmin.json.
 *
 *   node contract/entriesadmin.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'entriesadmin.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd${String(n).padStart(2, '0')}`;
const C1 = '64a0000000000000000000c1';
const DAY = 864e5;
const KIDS = ['', 'Ana', 'Ben', 'Cal', 'Dan', 'Eve', 'Fay', 'Gus', 'Hal', 'Ivy', 'Jo', 'Kim'];
const SUPER = '/api/superadmin/fix/entries';
// The seeder stores an undefined field as null; an absent one must be deleted.
const clean = (o) => { Object.keys(o).forEach((k) => o[k] === undefined && delete o[k]); return o; };

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(n * DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(3, 'Lions')];
  const born = (y) => L.date(Date.parse(`${y}-05-06`));
  const kid = (n, gender, year, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: KIDS[n], lastName: n === 11 ? '' : 'Kid', loginId: `${KIDS[n].toLowerCase()}.kid.060515`, gender,
    dateOfBirth: born(year), password: L.hash(`Player-Pass-${n}`), isActive: true, levelTeams: [], ...at(DAY), ...extra,
  });
  s.players = [
    ...s.players,
    kid(1, 'Female', 2015), kid(2, 'Male', 2015), kid(3, 'Male', 2015), kid(4, 'Male', 2015), kid(5, 'Male', 2015),
    kid(6, 'Male', 2015), kid(7, 'Male', 2010), kid(8, 'Female', 2015), kid(9, 'Male', 2015), kid(10, 'Male', 2013),
    clean(kid(11, 'Female', 2015, { loginId: undefined })),
  ];
  const P = (n, gender, ageGroup, apparatus) => ({ player: L.oid(pid(n)), gender, ageGroup, ...(apparatus !== undefined ? { apparatus } : {}) });
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const entry = (t, players, extra = {}) => clean({ _id: sid(), team: L.oid(tid(t)), coach: L.oid(C1), players, isSubmitted: false, paymentStatus: 'pending', isActive: true, ...extra });
  const groups = [['Male', 'Under12'], ['Female', 'Under12'], ['Male', 'Under14'], ['Female', 'CustomTeens']].map(([gender, ageGroup]) => ({ gender, ageGroup }));
  const meet = (n, name, registeredTeams, extra = {}) => clean({
    _id: L.oid(mid(n)), name, level: 'district', place: 'Pune', year: 2026, status: 'upcoming',
    startDate: L.date(Date.parse('2026-12-30')), endDate: L.date(Date.parse('2026-12-31')), competitionTypes: ['competition_1', 'competition_3'],
    admins: [], ageGroups: groups, customAgeGroups: [{ key: 'CustomTeens', label: 'Teens', minAge: 10, maxAge: 15 }],
    playerFee: 500, maxTeamSize: 4, isDeleted: false, registeredTeams, ...at(DAY), ...extra,
  });
  s.competitions = [
    ...s.competitions,
    meet(1, 'District Meet', [
      entry(1, [P(1, 'Female', 'Under12', { competition_1: ['Pole Mallakhamb'] }), P(2, 'Male', 'Under12', 'Rope Mallakhamb'), P(10, 'Male', 'Under14')], {
        isSubmitted: true, paymentStatus: 'completed', paymentAmount: 1500, submittedAt: L.date(L.NOW - 2 * DAY),
        paidEntries: [{ player: L.oid(pid(1)), amount: 500, paidAt: L.date(L.NOW - 2 * DAY) }],
      }),
      entry(2, [P(3, 'Male', 'Under12'), P(4, 'Male', 'Under12'), P(5, 'Male', 'Under12'), P(6, 'Male', 'Under12'), P(11, 'Female', 'Under12')]),
      entry(9, []),
    ]),
    meet(2, 'Open Meet', [entry(1, [], { paymentStatus: undefined })], { ageGroups: [], maxTeamSize: 0, playerFee: undefined, competitionTypes: [] }),
    meet(3, 'Gone Meet', [entry(1, [])], { isDeleted: true }),
  ];
  s.scores = [
    { _id: L.oid('64c10000000000000000c001'), competition: L.oid(mid(1)), teamId: L.oid(tid(1)), gender: 'Female', ageGroup: 'Under12', competitionType: 'competition_1',
      playerScores: [{ _id: L.oid('64c10000000000000000c101'), playerId: L.oid(pid(1)), playerName: 'Ana Kid', finalScore: 8.5 }], ...at(DAY) },
    { _id: L.oid('64c10000000000000000c002'), competition: L.oid(mid(1)), teamId: L.oid(tid(2)), gender: 'Male', ageGroup: 'Under12', competitionType: 'competition_1',
      playerScores: [{ _id: L.oid('64c10000000000000000c102'), playerId: L.oid(pid(2)), playerName: 'Ben Kid', finalScore: 7 }], ...at(DAY) },
  ];
  const tx = (n, t, amount, extra = {}) => ({
    _id: L.oid(`64d10000000000000000d00${n}`), competition: L.oid(mid(1)), team: L.oid(tid(t)), coach: L.oid(C1), source: 'coach', type: 'team_submission',
    amount, paymentStatus: 'completed', ...at(n * DAY), ...extra,
  });
  s.transactions = [tx(1, 1, 1500, { description: 'Team submission', metadata: { kind: 'razorpay' } }), tx(2, 1, 500), tx(3, 2, 100)];
  return s;
}

const sa = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const E = (m, t, rest = '') => `${SUPER}/${mid(m)}/${tid(t)}${rest}`;
const R = 'Parent asked at the desk';

const STEPS = [
  { name: 'super: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'admin: not a super admin', actor: 'admin', method: 'GET', path: `${SUPER}/${mid(1)}`, userType: 'admin' },
  // ---- reading
  sa('teams: a bad meet id', 'GET', `${SUPER}/x`),
  sa('teams: a deleted meet', 'GET', `${SUPER}/${mid(3)}`),
  sa('teams: by name, an unknown team last', 'GET', `${SUPER}/${mid(1)}`),
  sa('teams: no payment status', 'GET', `${SUPER}/${mid(2)}`),
  sa('entry: bad ids', 'GET', `${SUPER}/x/y`),
  sa('entry: a team not entered', 'GET', E(1, 3)),
  sa('entry: Tigers (scored, ages, apparatus, money)', 'GET', E(1, 1)),
  sa('entry: no team document', 'GET', E(1, 9)),
  sa('entry: a meet with no settings', 'GET', E(2, 1)),
  // ---- adding
  sa('add: no reason', 'POST', E(1, 1, '/players'), { playerId: pid(8) }),
  sa('add: a short reason', 'POST', E(1, 1, '/players'), { playerId: pid(8), reason: ' abc ' }),
  sa('add: a team not entered', 'POST', E(1, 3, '/players'), { playerId: pid(8), reason: R }),
  sa('add: no player', 'POST', E(1, 1, '/players'), { reason: R }),
  sa('add: no such player', 'POST', E(1, 1, '/players'), { playerId: pid(99), reason: R }),
  sa('add: already entered here', 'POST', E(1, 1, '/players'), { playerId: pid(2), reason: R }),
  sa('add: entered for another team', 'POST', E(1, 1, '/players'), { playerId: pid(3), reason: R }),
  sa('add: no gender', 'POST', E(1, 1, '/players'), { playerId: pid(8), reason: R, ageGroup: 'Under12' }),
  sa('add: not an age group', 'POST', E(1, 1, '/players'), { playerId: pid(8), reason: R, gender: 'Female', ageGroup: 'Under99' }),
  sa('add: a group not run for the gender', 'POST', E(1, 1, '/players'), { playerId: pid(8), reason: R, gender: 'Female', ageGroup: 'Under14' }),
  sa('add: a custom group not run (meet runs no groups)', 'POST', E(2, 1, '/players'), { playerId: pid(8), reason: R, gender: 'Female', ageGroup: 'CustomTeens' }),
  sa('add: an unknown apparatus', 'POST', E(1, 1, '/players'), { playerId: pid(8), reason: R, gender: 'Female', ageGroup: 'Under12', apparatus: ['Pole Mallakhamb', 'Trampoline'] }),
  sa('add: too old', 'POST', E(1, 1, '/players'), { playerId: pid(7), reason: R, gender: 'Male', ageGroup: 'Under12' }),
  sa('add: too old, by override', 'POST', E(1, 1, '/players'), { playerId: pid(7), reason: R, gender: 'Male', ageGroup: 'Under12', overrideAge: true, apparatus: { competition_1: 'Pole Mallakhamb', junk: ['x'], competition_3: [] } }),
  sa('add: a full squad', 'POST', E(1, 2, '/players'), { playerId: pid(9), reason: R, gender: 'Male', ageGroup: 'Under12' }),
  sa('add: a full squad, by override', 'POST', E(1, 2, '/players'), { playerId: pid(9), reason: R, gender: 'Male', ageGroup: 'Under12', overrideLimit: 'yes', apparatus: ' Rope Mallakhamb ' }),
  sa('add: any COP group where the meet lists none', 'POST', E(2, 1, '/players'), { playerId: pid(8), reason: R, gender: 'Female', ageGroup: 'Under14' }),
  // ---- changing
  sa('update: a bad player id', 'PUT', E(1, 1, '/players/x'), { reason: R }),
  sa('update: not in the squad', 'PUT', E(1, 1, `/players/${pid(8)}`), { reason: R }),
  sa('update: no reason', 'PUT', E(1, 1, `/players/${pid(2)}`), {}),
  sa('update: apparatus only (a scored athlete may)', 'PUT', E(1, 1, `/players/${pid(1)}`), { reason: R, apparatus: ['Rope Mallakhamb'] }),
  sa('update: nothing given keeps all', 'PUT', E(1, 1, `/players/${pid(2)}`), { reason: R }),
  sa('update: a scored athlete cannot move', 'PUT', E(1, 1, `/players/${pid(1)}`), { reason: R, ageGroup: 'CustomTeens' }),
  sa('update: too old to move down', 'PUT', E(1, 1, `/players/${pid(10)}`), { reason: R, ageGroup: 'Under12' }),
  sa('update: a bad gender', 'PUT', E(1, 1, `/players/${pid(10)}`), { reason: R, gender: 'Other' }),
  sa('update: into a full squad', 'PUT', E(1, 2, `/players/${pid(11)}`), { reason: R, gender: 'Male' }),
  sa('update: moving within the same squad is room', 'PUT', E(1, 2, `/players/${pid(6)}`), { reason: R, apparatus: 'Pole Mallakhamb', gender: 'Male', ageGroup: 'Under12' }),
  sa('update: into a full squad, by override', 'PUT', E(1, 2, `/players/${pid(11)}`), { reason: R, gender: 'Male', overrideLimit: true }),
  sa('update: too old, by override, to a custom group', 'PUT', E(1, 1, `/players/${pid(10)}`), { reason: R, gender: 'Female', ageGroup: 'CustomTeens', overrideAge: 1 }),
  // ---- removing
  sa('remove: a bad player id', 'POST', E(1, 1, '/players/x/remove'), { reason: R }),
  sa('remove: not in the squad', 'POST', E(1, 1, `/players/${pid(8)}/remove`), { reason: R }),
  sa('remove: scored', 'POST', E(1, 1, `/players/${pid(1)}/remove`), { reason: R }),
  sa('remove: scored for another team only', 'POST', E(1, 1, `/players/${pid(2)}/remove`), { reason: R }),
  // ---- status
  sa('status: no reason', 'POST', E(1, 2, '/status'), { isSubmitted: true }),
  sa('status: nothing to change', 'POST', E(1, 2, '/status'), { reason: R }),
  sa('status: a bad payment status', 'POST', E(1, 2, '/status'), { reason: R, paymentStatus: 'paid' }),
  sa('status: submit (string true)', 'POST', E(1, 2, '/status'), { reason: R, isSubmitted: 'true' }),
  sa('status: payment failed', 'POST', E(1, 2, '/status'), { reason: R, paymentStatus: 'failed' }),
  sa('status: reopen a paid team (players kept as paid)', 'POST', E(1, 1, '/status'), { reason: R, isSubmitted: false }),
  sa('status: reopen an unpaid team', 'POST', E(1, 2, '/status'), { reason: R, isSubmitted: 'no' }),
  sa('status: paid while open', 'POST', E(1, 2, '/status'), { reason: R, paymentStatus: 'completed' }),
  sa('status: an open paid team is not reopened (no paid entries)', 'POST', E(1, 2, '/status'), { reason: R, isSubmitted: false }),
  sa('status: submit again keeps submittedAt', 'POST', E(1, 1, '/status'), { reason: R, isSubmitted: true, paymentStatus: 'pending' }),
  sa('status: a meet with no payment status', 'POST', E(2, 1, '/status'), { reason: R, isSubmitted: false }),
  // ---- money
  sa('money: no reason', 'POST', E(1, 1, '/money'), { kind: 'payment', amount: 100 }),
  sa('money: no kind', 'POST', E(1, 1, '/money'), { reason: R, amount: 100 }),
  sa('money: zero', 'POST', E(1, 1, '/money'), { reason: R, kind: 'payment', amount: 0 }),
  sa('money: not a number', 'POST', E(1, 1, '/money'), { reason: R, kind: 'payment', amount: 'lots' }),
  sa('money: too much', 'POST', E(1, 1, '/money'), { reason: R, kind: 'refund', amount: 10000001 }),
  sa('money: a payment (cash by default)', 'POST', E(1, 1, '/money'), { reason: R, kind: 'payment', amount: '250.5' }),
  sa('money: a refund, method and note cut', 'POST', E(1, 1, '/money'), { reason: R, kind: 'refund', amount: 10000000, method: `  bank transfer ${'x'.repeat(50)}`, note: 'n'.repeat(320) }),
  sa('money: no team document', 'POST', E(1, 9, '/money'), { reason: R, kind: 'payment', amount: 1, method: '' }),
  sa('entry: Tigers after it all', 'GET', E(1, 1)),
];

recordSteps({
  label: 'entriesadmin',
  script: 'entriesadmin.js',
  out: OUT,
  mongoPort: 27173,
  nodePort: 5145,
  db: 'twin_test_entriesadmin_e2e',
  collections: ['competitions', 'transactions', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
