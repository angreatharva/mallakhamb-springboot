#!/usr/bin/env node
'use strict';
/**
 * Panel writes oracle (Stage 4 wave 4b, panel P2): Node's real server in production (contract/login.js's settings)
 * seating judges: POST /api/admin/judges, PUT and DELETE /api/admin/judges/:judgeId, POST /api/admin/judges/bulk
 * (validators, the after-the-meet lock, the USER_* audit wrapper) and the Super Admin's same four (none of those):
 * contract/panelwrites.json.
 *
 *   node contract/panelwrites.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'panelwrites.json');
const COMP = '64c000000000000000000009';
const LOCKED = '64c0000000000000000000cc';
const acc = (n) => `64a0000000000000000000b${n}`;
const seat = (n) => `64e00000000000000000e${String(n).padStart(3, '0')}`;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  const person = (n, firstName, lastName, email, extra = {}) => ({
    _id: L.oid(acc(n)), firstName, lastName, email, password: L.hash(`Judge-Pass-${n}`),
    stateUnit: 'MH', certificationLevel: 'State', isActive: true, ...base, ...extra,
  });
  s.judges.push(
    person(6, 'Ann', 'Lee', 'ann@x.test'),
    person(7, 'Bo', 'Rao', 'bo@x.test'),
    person(8, 'Cy', 'Jones', 'cy.jo@x.test', { isActive: false }),
    person(9, 'Di', 'Joshi', 'di@x.test'),
  );
  s.admins.find((a) => a.email === 'admin@x.test').competitions.push(L.oid(LOCKED));
  let k = 0;
  const put = (account, competition, gender, ageGroup, judgeType, judgeNo, extra = {}) => ({
    _id: L.oid(seat(++k)), judgeAccount: account ? L.oid(acc(account)) : null, competition: L.oid(competition), competitionTypes: ['competition_1'],
    gender, ageGroup, apparatus: null, judgeNo, judgeType, isActive: Boolean(account), ...base, ...extra,
  });
  s.judgeassignments = [
    put(1, COMP, 'Male', 'Under12', 'Senior Judge', 1), // e001
    put(7, COMP, 'Male', 'Under12', 'Judge 1', 2), // e002
    put(null, COMP, 'Male', 'Under12', 'Judge 2', 3), // e003 an empty seat
    put(9, COMP, 'Male', 'Under12', 'Scorer', 7), // e004 legacy Scorer on 7, seat 6 free
    put(9, COMP, 'Female', 'Under12', 'Scorer', 7), // e005 legacy Scorer on 7 ...
    put(6, COMP, 'Female', 'Under12', 'Time Keeper', 6), // e006 ... with a legacy Time Keeper on 6
    put(6, COMP, 'Male', 'Under16', 'Judge 1', 2, { apparatus: ROPE }), // e007
    put(1, COMP, 'Female', 'Under14', 'Judge 3', 4, { apparatus: ROPE }), // e008 the bulk panel's existing seat 4
  ];
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
      startDate: L.date(L.NOW), endDate: L.date(L.NOW + 864e5), competitionTypes: ['competition_1', 'competition_2'],
      ageGroups: [], customAgeGroups: [], admins: [], registeredTeams: [], isDeleted: false, ...base,
    },
    {
      _id: L.oid(LOCKED), name: 'Old Meet', level: 'district', place: 'Pune', year: 2026, status: 'completed',
      startDate: L.date(L.NOW - 30 * 864e5), endDate: L.date(L.NOW - 20 * 864e5), competitionTypes: ['competition_1'],
      ageGroups: [], customAgeGroups: [], admins: [], registeredTeams: [], isDeleted: false, ...base,
    },
  );
  return s;
}

const UA = { 'User-Agent': 'twinrun-panel/1', 'X-Correlation-ID': 'corr-panel-1', 'X-Forwarded-For': '203.0.113.7' };
const inMeet = { sendHeaders: { 'x-competition-id': COMP, ...UA } };
const step = (actor, userType, extra = {}) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body ? { body } : {}), ...extra });
const admin = step('admin', 'admin', inMeet);
const sup = step('super', 'superadmin', { sendHeaders: UA });
const J = '/api/admin/judges';
const S = '/api/superadmin/judges';
const one = (extra) => ({ gender: 'Male', ageGroup: 'Under14', judgeNo: 3, judgeType: 'Judge 2', competitionTypes: ['competition_1'], apparatus: POLE, ...extra });

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'judge: signs in', actor: 'judge', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  // ---- one seat
  admin('create: nothing given', 'POST', J, {}),
  admin('create: every field wrong', 'POST', J, { gender: 'X', ageGroup: 'Under99', judgeNo: 9, judgeType: 'Boss', judgeAccount: 'nope', competition: 'nope', apparatus: 'Pole' }),
  admin('create: a deactivated account', 'POST', J, one({ judgeAccount: acc(8) })),
  admin('create: no such account', 'POST', J, one({ judgeAccount: '64a0000000000000000000bf' })),
  admin('create: seated (body competition and extras ignored)', 'POST', J, one({ judgeAccount: acc(6), competition: LOCKED, name: 'Ann', password: 'x', isActive: false })),
  admin('create: the same person twice on a panel', 'POST', J, one({ judgeAccount: acc(6), judgeNo: 4, judgeType: 'Judge 3' })),
  admin('create: Scorer', 'POST', J, one({ judgeAccount: acc(7), judgeNo: 6, judgeType: 'Scorer' })),
  admin('create: the Scorer keeps time too', 'POST', J, one({ judgeAccount: acc(7), judgeNo: 7, judgeType: 'Time Keeper' })),
  admin('create: a taken seat number', 'POST', J, one({ judgeAccount: acc(9) })),
  admin('create: category-wide (blank apparatus), no types', 'POST', J, { gender: 'Female', ageGroup: 'AllAges', judgeNo: 1, judgeType: 'Senior Judge', judgeAccount: acc(9), apparatus: '' }),
  admin('create: a whole-category seat clashes with an apparatus seat', 'POST', J, one({ gender: 'Male', ageGroup: 'Under12', judgeNo: 4, judgeType: 'Judge 3', judgeAccount: acc(1), apparatus: ROPE })),
  admin('create: one person, two Scorer seats on a panel', 'POST', J, one({ gender: 'Male', ageGroup: 'Under12', judgeNo: 6, judgeType: 'Scorer', judgeAccount: acc(9), apparatus: ROPE })),
  admin('create: the same person in another competition type', 'POST', J, one({ gender: 'Male', ageGroup: 'Under16', judgeAccount: acc(6), competitionTypes: ['competition_2'], apparatus: ROPE })),
  admin('create: a Scorer on seat 7 lands on 6', 'POST', J, one({ gender: 'Female', ageGroup: 'Under16', judgeNo: 7, judgeType: 'Scorer', judgeAccount: acc(1) })),
  // ---- change who sits in a seat
  admin('update: not an id', 'PUT', `${J}/nope`, { judgeAccount: acc(6) }),
  admin('update: no such seat', 'PUT', `${J}/64e00000000000000000e0ff`, { judgeAccount: acc(6) }),
  admin('update: a bad account id and isActive', 'PUT', `${J}/${seat(3)}`, { judgeAccount: 'x', isActive: 'maybe' }),
  admin('update: fill the empty seat (name and password dropped)', 'PUT', `${J}/${seat(3)}`, { judgeAccount: acc(6), name: 'Z', username: 'z', password: 'p', judgeNo: 3 }),
  admin('update: the same person picked again', 'PUT', `${J}/${seat(1)}`, { judgeAccount: acc(1) }),
  admin('update: someone already on the panel', 'PUT', `${J}/${seat(2)}`, { judgeAccount: acc(1) }),
  admin('update: a deactivated account', 'PUT', `${J}/${seat(2)}`, { judgeAccount: acc(8) }),
  admin('update: isActive only', 'PUT', `${J}/${seat(7)}`, { isActive: 'false' }),
  admin('update: a legacy Scorer moves to seat 6', 'PUT', `${J}/${seat(4)}`, {}),
  admin('update: a legacy Scorer stays on 7 when 6 is taken', 'PUT', `${J}/${seat(5)}`, { judgeAccountId: acc(7) }),
  admin('update: an invalid age group', 'PUT', `${J}/${seat(7)}`, { ageGroup: 'Under99' }),
  // ---- empty a seat
  admin('delete: not an id', 'DELETE', `${J}/nope`),
  admin('delete: no such seat', 'DELETE', `${J}/64e00000000000000000e0ff`),
  admin('delete: vacated', 'DELETE', `${J}/${seat(2)}`),
  admin('update: the vacated person can sit elsewhere now', 'PUT', `${J}/${seat(3)}`, { judgeAccount: acc(7) }),
  // ---- a whole panel
  admin('bulk: nothing given', 'POST', `${J}/bulk`, {}),
  admin('bulk: wrong shapes', 'POST', `${J}/bulk`, { gender: 'Male', ageGroup: 'Under12', competitionTypes: ['competition_9'], apparatus: 'Rope', judges: [{ judgeNo: 0, judgeType: 'X', judgeAccount: 'y' }] }),
  admin('bulk: too many seats', 'POST', `${J}/bulk`, { gender: 'Male', ageGroup: 'Under12', competitionTypes: ['competition_1'], judges: Array.from({ length: 8 }, () => ({ judgeNo: 1, judgeType: 'Judge 1' })) }),
  admin('bulk: seat a panel', 'POST', `${J}/bulk`, {
    gender: 'Female', ageGroup: 'Under14', competitionTypes: ['competition_1'], apparatus: ROPE,
    judges: [
      { judgeNo: 1, judgeType: 'Senior Judge', judgeAccount: acc(6) },
      { judgeNo: 2, judgeType: 'Judge 1', judgeAccount: acc(7) },
      { judgeNo: 3, judgeType: 'Judge 2', judgeAccount: '' },
      { judgeNo: 4, judgeType: 'Judge 3', judgeAccount: acc(9), extra: 'kept?' },
      { judgeNo: 5, judgeType: 'Judge 4', judgeAccount: acc(8) },
      { judgeNo: 6, judgeType: 'Scorer', judgeAccount: acc(6) },
    ],
  }),
  admin('bulk: reseat with a second type, a mismatched seat', 'POST', `${J}/bulk`, {
    gender: 'Female', ageGroup: 'Under14', competitionTypes: ['competition_2', 'competition_1'], apparatus: ROPE,
    judges: [
      { judgeNo: 1, judgeType: 'Senior Judge', judgeAccount: acc(1) },
      { judgeNo: 7, judgeType: 'Judge 1', judgeAccount: acc(6) },
      { judgeNo: 5, judgeType: 'Judge 4', judgeAccountId: acc(6) },
    ],
  }),
  admin('bulk: no apparatus', 'POST', `${J}/bulk`, { gender: 'Male', ageGroup: 'Under10', competitionTypes: ['competition_1'], judges: [{ judgeNo: 1, judgeType: 'Senior Judge', judgeAccount: acc(9) }] }),
  admin('bulk: no apparatus again (updates the seat)', 'POST', `${J}/bulk`, { gender: 'Male', ageGroup: 'Under10', competitionTypes: ['competition_1'], judges: [{ judgeNo: 1, judgeType: 'Senior Judge', judgeAccount: acc(6) }] }),
  // ---- the lock and the guard
  step('admin', 'admin', { sendHeaders: { 'x-competition-id': LOCKED, ...UA } })('create: the meet has ended', 'POST', J, one({ judgeAccount: acc(6) })),
  step('judge', 'judge', { sendHeaders: { 'x-competition-id': COMP, ...UA } })('create: a judge is refused', 'POST', J, one({ judgeAccount: acc(6) })),
  // ---- the Super Admin (no validators, no lock, no audit wrapper)
  sup('super create: no competition', 'POST', S, one({ judgeAccount: acc(9) })),
  sup('super create: in a meet', 'POST', S, one({ judgeAccount: acc(9), competition: COMP, gender: 'Female', judgeNo: 2, judgeType: 'Judge 1' })),
  sup('super create: in an ended meet', 'POST', S, one({ judgeAccount: acc(1), competition: LOCKED })),
  sup('super create: a bad judge number', 'POST', S, one({ judgeAccount: acc(1), competition: COMP, gender: 'Female', judgeNo: 'abc' })),
  sup('super create: a bad number and a bad gender', 'POST', S, one({ judgeNo: 'abc', gender: 'X', judgeAccount: acc(1), competition: COMP })),
  sup('super create: a bad number, no seat type', 'POST', S, { judgeNo: 'abc', gender: 'Male', ageGroup: 'Under14', judgeAccount: acc(1), competition: COMP }),
  sup('super bulk: no top-level gender', 'POST', `${S}/bulk`, { competition: COMP, ageGroup: 'Under18', competitionTypes: ['competition_1'], judges: [{ gender: 'Male', judgeNo: 2, judgeType: 'Judge 1', judgeAccount: acc(9) }] }),
  sup('super update: isActive', 'PUT', `${S}/${seat(1)}`, { isActive: false }),
  sup('super update: not an id', 'PUT', `${S}/nope`, { isActive: false }),
  sup('super bulk', 'POST', `${S}/bulk`, { competition: COMP, gender: 'Male', ageGroup: 'Under18', competitionTypes: ['competition_1'], apparatus: POLE, judges: [{ judgeNo: 1, judgeType: 'Senior Judge', judgeAccount: acc(7) }, { judgeNo: 2, judgeType: 'Judge 1', judgeAccount: 'nope' }] }),
  sup('super delete: removes the seat', 'DELETE', `${S}/${seat(1)}`),
  sup('super delete: no such seat', 'DELETE', `${S}/64e00000000000000000e0ff`),
  sup('super delete: not an id', 'DELETE', `${S}/nope`),
];

recordSteps({
  label: 'panelwrites',
  script: 'panelwrites.js',
  out: OUT,
  mongoPort: 27176,
  nodePort: 5148,
  // the replay's database name, as it appears in the server's own E11000 text
  db: 'twin_test_java_login_e2e',
  collections: ['judgeassignments', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
