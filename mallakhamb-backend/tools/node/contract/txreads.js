#!/usr/bin/env node
'use strict';
/**
 * The payment reads (Stage 4, payment PY3): Node's real server in production (contract/login.js's settings) answering
 * GET /api/admin/transactions{,/summary,/:transactionId} and GET /api/superadmin/transactions. Transactions of two
 * meets, every status, a missing amount, a deleted row, a team and a coach that no longer exist, entered squads.
 * Output: contract/txreads.json.
 *
 *   node contract/txreads.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'txreads.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const COMP_D = '64c0000000000000000000de';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const X = (n) => `64e00000000000000000000${n}`;
const DAY = 864e5;
const iso = (ms) => new Date(ms).toISOString();

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(ms), updatedAt: L.date(ms), __v: 0 });
  const base = at(L.NOW - 9 * DAY);
  s.coaches.push({ _id: L.oid(C(2)), firstName: 'Dee', lastName: 'Coach', email: 'c2@x.test', phone: '9000000002', password: L.hash('Coach-Pass-1'), isActive: true, ...base });
  s.teams = [1, 2].map((n) => ({ _id: L.oid(T(n)), name: ['', 'Tigers', 'Lions'][n], coach: L.oid(C(n)), isActive: true, coCoaches: [], ...base }));
  const kid = (n, firstName, lastName, gender) => ({
    _id: L.oid(P(n)), firstName, lastName, gender, dateOfBirth: L.date(Date.parse('2014-02-03T00:00:00Z')), loginId: `${firstName.toLowerCase()}.${n}`, isActive: true, levelTeams: [], ...base,
  });
  s.players.push(kid(1, 'Asha', 'Rao', 'Female'), kid(2, 'Ravi', 'Kale', 'Male'), kid(3, 'Ria', 'D&#x27;Souza', 'Female'));
  const entry = (id, gender, ageGroup, apparatus) => ({ player: L.oid(id), gender, ageGroup, apparatus });
  const meet = (id) => s.competitions.find((c) => c._id.$oid === id);
  meet(COMP_B).registeredTeams = [{ team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: true, paymentStatus: 'completed', players: [entry(P(3), 'Female', 'Under14', ['Rope Mallakhamb'])] }];
  s.competitions.push({
    _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', year: 2026, status: 'upcoming',
    startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), playerFee: 300, isDeleted: false,
    registeredTeams: [
      { team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: true, paymentStatus: 'completed', paymentAmount: 725, players: [entry(P(1), 'Female', 'Under14', ['Rope Mallakhamb']), entry('64a0000000000000000000ff', 'Male', 'Under12', ['Pole Mallakhamb'])] },
      { team: L.oid(T(2)), coach: L.oid(C(2)), isSubmitted: false, paymentStatus: 'pending', players: [entry(P(2), 'Male', 'Under14', ['Pole Mallakhamb', 'Hanging Mallakhamb'])] },
    ],
    ...base,
  });
  const tx = (n, fields, ms) => ({ _id: L.oid(X(n)), source: 'coach', type: 'team_submission', description: `Payment ${n}`, isDeleted: false, ...fields, ...at(ms) });
  s.transactions = [
    tx(1, { competition: L.oid(COMP), team: L.oid(T(1)), coach: L.oid(C(1)), amount: 725, paymentStatus: 'completed', metadata: { razorpay_payment_id: 'pay_1' } }, L.NOW - 1 * DAY),
    tx(2, { competition: L.oid(COMP), team: L.oid(T(2)), coach: L.oid(C(2)), amount: 300.5, paymentStatus: 'pending' }, L.NOW - 2 * DAY),
    tx(3, { competition: L.oid(COMP), team: L.oid(T(1)), coach: L.oid(C(1)), paymentStatus: 'failed' }, L.NOW - 3 * DAY),
    // a team never entered here, and no coach: the Super Admin's own row
    tx(4, { source: 'superadmin', type: 'player_add', competition: L.oid(COMP), team: L.oid('64f0000000000000000000f9'), admin: L.oid('64a0000000000000000000a2'), amount: 100, paymentStatus: 'completed' }, L.NOW - 4 * DAY),
    tx(5, { competition: L.oid(COMP_B), team: L.oid(T(1)), coach: L.oid(C(1)), amount: 999, paymentStatus: 'completed' }, L.NOW - 5 * DAY),
    tx(6, { competition: L.oid(COMP), team: L.oid(T(1)), coach: L.oid(C(1)), amount: 50, paymentStatus: 'completed', isDeleted: true }, L.NOW - 6 * DAY),
    // a coach since deleted
    tx(7, { competition: L.oid(COMP), team: L.oid(T(2)), coach: L.oid('64a0000000000000000000c9'), amount: 0, paymentStatus: 'pending' }, L.NOW - 7 * DAY),
    // a meet since deleted: no squad attached
    tx(8, { competition: L.oid(COMP_D), team: L.oid(T(1)), coach: L.oid(C(1)), amount: 10, paymentStatus: 'completed' }, L.NOW - 8 * DAY),
    // enough rows that the default page (10) shows
    ...[1, 2, 3, 4, 5].map((n) => ({ ...tx(9, { competition: L.oid(COMP), team: L.oid(T(2)), coach: L.oid(C(2)), amount: n, paymentStatus: 'completed' }, L.NOW - (10 + n) * DAY), _id: L.oid(`64e0000000000000000001a${n}`) })),
  ];
  s.competitions.push({ _id: L.oid(COMP_D), name: 'Gone Meet', level: 'district', place: 'Pune', isDeleted: true, registeredTeams: [{ team: L.oid(T(1)), coach: L.oid(C(1)), players: [entry(P(1), 'Female', 'Under14', ['Rope Mallakhamb'])] }], ...base });
  return s;
}

const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const ad = (name, p, actor = 'ada', userType = 'admin') => ({ name, actor, method: 'GET', path: p, userType });
const tx = (q = '', meet = COMP) => `/api/admin/transactions${q ? `?${q}&` : '?'}competitionId=${meet}`;
const one = (id, meet = COMP) => `/api/admin/transactions/${id}?competitionId=${meet}`;

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  // ---- the summary
  ad('summary', `/api/admin/transactions/summary?competitionId=${COMP}`),
  ad('summary: no meet', '/api/admin/transactions/summary'),
  ad('summary: a meet not assigned', `/api/admin/transactions/summary?competitionId=${COMP_B}`),
  ad('summary: a coach', `/api/admin/transactions/summary?competitionId=${COMP}`, 'cy', 'coach'),
  ad('summary: the Super Admin', `/api/admin/transactions/summary?competitionId=${COMP}`, 'sam', 'superadmin'),
  ad('summary: the Super Admin, other meet', `/api/admin/transactions/summary?competitionId=${COMP_B}`, 'sam', 'superadmin'),
  // ---- the list
  ad('list', tx()),
  ad('list: page 2 of 2', tx('page=2&limit=2')),
  ad('list: past the end', tx('page=9&limit=2')),
  ad('list: completed', tx('status=completed')),
  ad('list: failed, padded', tx('status=%20failed%20')),
  ad('list: bad status', tx('status=paid')),
  ad('list: a date range', tx(`startDate=${iso(L.NOW - 3.5 * DAY)}&endDate=${iso(L.NOW - 1.5 * DAY)}`)),
  ad('list: ends at a row\'s instant', tx(`startDate=${iso(L.NOW - 2.5 * DAY)}&endDate=${iso(L.NOW - 2 * DAY)}`)),
  ad('list: page 2, default size', tx('page=2')),
  ad('list: a deleted meet', tx('', COMP_D), 'sam', 'superadmin'),
  ad('all: a deleted meet', `/api/superadmin/transactions?competitionId=${COMP_D}`, 'sam', 'superadmin'),
  ad('list: a day only', tx('startDate=2026-01-01&endDate=2099-01-01')),
  ad('list: end before start', tx(`startDate=${iso(L.NOW)}&endDate=${iso(L.NOW - DAY)}`)),
  ad('list: a start only', tx(`startDate=${iso(L.NOW - 1.5 * DAY)}`)),
  ad('list: not a date', tx('startDate=yesterday')),
  ad('list: one team', tx(`teamId=${T(2)}`)),
  ad('list: bad team id', tx('teamId=nope')),
  ad('list: one coach', tx(`coachId=${C(1)}`)),
  ad('list: bad coach id', tx('coachId=12')),
  ad('list: limit too big', tx('limit=101')),
  ad('list: page 0', tx('page=0')),
  ad('list: page not a number', tx('page=abc')),
  ad('list: limit 1', tx('limit=1')),
  ad('list: the Super Admin, other meet', tx('', COMP_B), 'sam', 'superadmin'),
  ad('list: a coach', tx(), 'cy', 'coach'),
  // ---- one transaction
  ad('one', one(X(1))),
  ad('one: no coach, no team', one(X(4))),
  ad('one: another meet\'s (not checked)', one(X(5))),
  ad('one: a deleted coach', one(X(7))),
  ad('one: deleted', one(X(6))),
  ad('one: unknown', one('64e0000000000000000000ee')),
  ad('one: bad id', one('nope')),
  // ---- the Super Admin's list
  ad('all: the Super Admin', '/api/superadmin/transactions', 'sam', 'superadmin'),
  ad('all: one meet', `/api/superadmin/transactions?competitionId=${COMP}`, 'sam', 'superadmin'),
  ad('all: a bad meet id', '/api/superadmin/transactions?competitionId=nope', 'sam', 'superadmin'),
  ad('all: an admin', '/api/superadmin/transactions', 'ada', 'admin'),
];

recordSteps({
  label: 'txreads',
  script: 'txreads.js',
  out: OUT,
  mongoPort: 27198,
  nodePort: 5170,
  db: 'twin_test_txreads_e2e',
  collections: ['transactions'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
