#!/usr/bin/env node
'use strict';
/**
 * Walk-in desk, saving a form's rows (Stage 4, walkin W4a): Node's real server in production (contract/login.js's
 * settings) answering an Admin or Super Admin at PUT /api/desk/drafts/:draftId/rows: the validator's per-row checks,
 * the form and meet refusals, and what a save keeps (registered rows locked, a dropped one put back, a known row's
 * scan and Excel facts, the written age group): contract/walkinsave.json.
 *
 *   node contract/walkinsave.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinsave.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const Q = (n) => `64a00000000000000000002${n}`;
const W = (n) => `64b10000000000000000000${n}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.admins[0].competitions.push(L.oid(COMP_C));
  const coach = (n, first) => ({ _id: L.oid(C(n)), firstName: first, lastName: 'Coach', email: `c${n}@x.test`, phone: `900000000${n}`, password: L.hash('Coach-Pass-1'), isActive: true, ...base });
  s.coaches.push(coach(2, 'Dee'), coach(3, 'Cyra'), coach(4, 'Noteam'), coach(5, 'Fresh'));
  s.teams = [1, 2, 3, 5].map((n) => ({ _id: L.oid(T(n)), name: ['', 'Tigers', 'Lions', 'Hawks', '', 'Eagles'][n], coach: L.oid(C(n)), isActive: true, ...base }));
  const kid = (n, firstName, lastName, gender, dob, extra = {}) => ({
    _id: L.oid(P(n)), firstName, lastName, gender, dateOfBirth: L.date(Date.parse(`${dob}T00:00:00Z`)), loginId: `${firstName.toLowerCase().replace(/[^a-z]/g, '')}.${n}`, isActive: true, levelTeams: [], ...base, ...extra,
  });
  s.players.push(
    kid(1, 'Asha', 'Rao', 'Female', '2014-02-03', { team: L.oid(T(1)) }),
    kid(2, 'Ravi', 'Kale', 'Male', '2015-05-05', { team: L.oid(T(2)), levelTeams: [{ level: 'district', team: L.oid(T(2)) }] }),
    kid(3, 'Meera', 'Joshi', 'Female', '2013-07-07'),
    kid(4, 'Om', 'Patil', 'Male', '2016-01-01', { team: L.oid(T(3)) }),
    kid(5, 'Sai', 'Dev', 'Male', '2014-09-09', { team: L.oid(T(1)) }),
    kid(6, 'Neha', 'Shah', 'Female', '2014-01-01'),
    kid(7, 'Ria', 'D&#x27;Souza', 'Female', '2012-03-03'),
    kid(8, 'Kai', 'Lee', 'Male', '2014-04-04', { team: L.oid(T(2)) }),
    kid(9, 'Tara', 'Nair', 'Female', '2014-06-07', { team: L.oid(T(1)) }),
  );
  const more = (n, firstName, lastName, gender, dob, extra = {}) => ({ ...kid(0, firstName, lastName, gender, dob, extra), _id: L.oid(Q(n)), loginId: `${firstName.toLowerCase()}.q${n}` });
  s.players.push(
    // this team's at this level only, through levelTeams: links itself
    more(0, 'Zoe', 'Kim', 'Female', '2013-05-05', { team: L.oid(T(5)), levelTeams: [{ level: 'district', team: L.oid(T(1)) }] }),
    // on this team, but another team holds them here: never automatic
    more(1, 'Leo', 'Das', 'Male', '2014-03-03', { team: L.oid(T(1)), levelTeams: [{ level: 'district', team: L.oid(T(2)) }] }),
    // another team's, entered by it in this meet
    more(2, 'Max', 'Roy', 'Male', '2015-02-02', { team: L.oid(T(3)) }),
    // close to Neha Shah by name on the same day
    more(3, 'Nina', 'Shah', 'Female', '2014-01-01'),
    ...[2, 3, 4, 5, 6].map((d, i) => more(4 + i, 'Neha', 'Shah', 'Female', `2014-01-0${d}`)),
  );
  const meet = (id) => s.competitions.find((c) => c._id.$oid === id);
  meet(COMP_B).registeredTeams = [];
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', status: 'upcoming',
      startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), feeDueDate: L.date(L.NOW - DAY),
      playerFee: 300, lateFee: 50, apparatusFees: { 'Hanging Mallakhamb': 25 }, maxTeamSize: 4, isDeleted: false,
      competitionTypes: ['competition_1', 'competition_2'],
      apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb', 'Hanging Mallakhamb'], Female: ['Rope Mallakhamb'] }, competition_2: { Male: ['Rope Mallakhamb'] } },
      ageGroups: [
        { gender: 'Male', ageGroup: 'Under10' }, { gender: 'Male', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'Under14' },
        { gender: 'Male', ageGroup: 'CustomOpen' },
        { gender: 'Female', ageGroup: 'Under12' }, { gender: 'Female', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under16' },
        { gender: 'Female', ageGroup: 'CustomMini' },
      ],
      customAgeGroups: [{ key: 'CustomOpen', label: 'Open', minAge: 15, maxAge: null }, { key: 'CustomMini', label: 'Mini', minAge: 5, maxAge: 7 }],
      registeredTeams: [
        {
          team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: false, paymentStatus: 'completed', paymentAmount: 300, paymentId: 'pay_9',
          players: [
            { player: L.oid(P(5)), gender: 'Male', ageGroup: 'Under14', apparatus: ['Pole Mallakhamb'] },
            { player: L.oid('64a0000000000000000000d2'), gender: 'Male', ageGroup: 'Under14', apparatus: ['Pole Mallakhamb', 'Hanging Mallakhamb'] },
            { player: L.oid('64a00000000000000000001f'), gender: 'Male', ageGroup: 'Under14' },
            { player: L.oid(P(1)), gender: 'Female', ageGroup: 'Under14', apparatus: ['Rope Mallakhamb'] },
          ],
          paidEntries: [{ player: L.oid(P(5)), gender: 'Male', ageGroup: 'Under14', amount: 300 }],
        },
        { team: L.oid(T(2)), coach: L.oid(C(2)), isSubmitted: false, players: [{ player: L.oid(P(4)), gender: 'Male', ageGroup: 'Under10' }] },
        { team: L.oid(T(3)), coach: L.oid(C(3)), isSubmitted: true, paymentStatus: 'completed', paymentAmount: 0, players: [{ player: L.oid(Q(2)), gender: 'Male', ageGroup: 'Under12' }] },
      ],
    },
    { _id: L.oid(COMP_C), name: 'Last Week', level: 'state', place: 'Pune', startDate: L.date(L.NOW - 8 * DAY), endDate: L.date(L.NOW - 7 * DAY), isDeleted: false, registeredTeams: [], ...base },
  );
  const row = (n, firstName, lastName, dateOfBirth, gender, ageGroup, apparatus, extra = {}) => ({
    _id: L.oid(`64b2000000000000000000${String(n).padStart(2, '0')}`), source: 'manual', firstName, lastName, dateOfBirth, dobRaw: '',
    gender, writtenAgeGroup: null, ageGroup, apparatus, confirmDuplicate: false, matchChoice: null, matchPlayer: null, player: null, loginId: null, entered: false, ...extra,
  });
  const draft = (n, coachN, teamN, status, rows, extra = {}) => ({
    _id: L.oid(W(n)), competition: L.oid(COMP), coach: L.oid(C(coachN)), team: L.oid(T(teamN)), createdBy: L.oid('64a0000000000000000000a1'),
    status, guardianConsent: false, rows, scans: [], imports: [], submitLockedAt: null, createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0, ...extra,
  });
  const scan = { source: 'ocr', page: 1, rowNo: 2, writtenAgeGroup: 'Under12', dobRaw: '3/2/14', confidence: { firstName: 0.9, lastName: 0.8, dateOfBirth: 0.75 } };
  s.walkinregistrations = [
    draft(1, 1, 1, 'draft', [
      row(1, 'ASHA', 'RAO', '2014-02-03', 'Female', 'Under14', ['Rope Mallakhamb'], scan),
      row(2, 'KAI', 'LEE', '2014-04-04', 'Male', 'Under14', ['Pole Mallakhamb'], { source: 'excel', excelRow: 7, writtenAgeGroup: null }),
      row(3, 'OM', 'PATIL', '2016-01-01', 'Male', 'Under10', ['Pole Mallakhamb'], { source: 'excel', excelRow: 8, writtenAgeGroup: 'Under14' }),
      row(4, 'ASHA', 'RAO', '2014-02-03', 'Female', 'Under14', ['Rope Mallakhamb'], { player: L.oid(P(1)), loginId: 'asha.1', entered: true }),
      row(5, 'SAI', 'DEV', '2014-09-09', 'Male', 'Under14', ['Pole Mallakhamb'], { player: L.oid(P(5)), loginId: 'sai.5', entered: false }),
      row(6, 'TARA', 'NAIR', '2014-06-07', 'Female', 'Under14', ['Rope Mallakhamb'], { writtenAgeGroup: 'Under10' }),
    ]),
    draft(2, 1, 1, 'submitted', [], { submittedAt: L.date(L.NOW - 36e5) }),
    draft(3, 1, 1, 'paid', [], { paidAt: L.date(L.NOW - 36e5) }),
    draft(4, 3, 3, 'draft', []),
    draft(5, 1, 1, 'draft', [], { competition: L.oid(COMP_B) }),
    draft(6, 1, 1, 'draft', [], { competition: L.oid(COMP_C) }),
  ];
  return s;
}

const step = (actor, userType) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body ? { body } : {}) });
const ad = step('ada', 'admin');
const su = step('sam', 'superadmin');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const draft = (n) => `/api/desk/drafts/${W(n)}/rows`;
const R = (n) => `64b2000000000000000000${String(n).padStart(2, '0')}`;
const one = { firstName: 'new', lastName: 'kid', dateOfBirth: '2015-01-01', gender: 'Male', ageGroup: 'Under12', apparatus: ['Pole Mallakhamb'] };

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  // ---- the validator
  ad('save: not an id', 'PUT', '/api/desk/drafts/nope/rows', { rows: [] }),
  ad('save: no rows list', 'PUT', draft(1), { rows: 'all of them' }),
  ad('save: every row field checked', 'PUT', draft(1), {
    rows: [
      { _id: 'nope', firstName: 'A'.repeat(61), lastName: 7, dateOfBirth: '2014-01-011', gender: 5, ageGroup: 9, apparatus: ['a', 'b', 'c', 'd'], confirmDuplicate: 'perhaps', matchChoice: 'maybe', matchPlayer: 'x' },
      { _id: null, gender: null, ageGroup: null, matchChoice: null, matchPlayer: null, firstName: 'ok' },
      'not a row',
    ],
    guardianConsent: 'maybe',
  }),
  ad('save: too many rows', 'PUT', draft(1), { rows: Array.from({ length: 121 }, () => ({})) }),
  // ---- whose form, and may it change
  ad('save: no such form', 'PUT', '/api/desk/drafts/64b100000000000000000009/rows', { rows: [] }),
  ad('save: not my meet', 'PUT', draft(5), { rows: [] }),
  ad('save: submitted already', 'PUT', draft(2), { rows: [] }),
  ad('save: paid already', 'PUT', draft(3), { rows: [] }),
  ad('save: the team is submitted', 'PUT', draft(4), { rows: [one] }),
  ad('save: an ended meet is locked', 'PUT', draft(6), { rows: [one] }),
  su('save: the Super Admin may still', 'PUT', draft(6), { rows: [one], guardianConsent: true }),
  // ---- what a save keeps
  ad('save: rows rewritten, registered rows kept', 'PUT', draft(1), {
    rows: [
      { _id: R(1), firstName: '  asha  ', lastName: 'rao   devi', dateOfBirth: ' 2014-2-3 ', gender: 'Female', ageGroup: 'Under14', apparatus: ['Rope Mallakhamb', 'Ladder Mallakhamb'], matchChoice: 'new', matchPlayer: P(1) },
      { _id: R(2), firstName: 'kai', lastName: 'lee', dateOfBirth: '2014-04-04', gender: 'Male', ageGroup: 'Under12', apparatus: ['Pole Mallakhamb'], matchChoice: 'existing', matchPlayer: P(8) },
      { _id: R(3), firstName: 'om', lastName: 'patil', dateOfBirth: '2016-01-01', gender: 'Male', ageGroup: 'Under10' },
      { _id: R(4), firstName: 'CHANGED', lastName: 'NAME' },
      { firstName: 'new', lastName: 'kid', dateOfBirth: '2015-01-01', gender: 'X', ageGroup: null, confirmDuplicate: true },
      { _id: '64b20000000000000000ffff', firstName: 'ghost', lastName: 'row', gender: 'Male', ageGroup: 'Under12', matchChoice: 'existing' },
      { _id: R(6), firstName: 'tara', lastName: 'nair', dateOfBirth: '2014-06-07', gender: 'Female', ageGroup: 'Under12', apparatus: ['Rope Mallakhamb'] },
    ],
    guardianConsent: true,
  }),
  ad('save: strings for booleans', 'PUT', draft(1), {
    rows: [{ _id: R(1), firstName: 'asha', lastName: 'rao', dateOfBirth: '2014-02-03', gender: 'Female', ageGroup: 'Under14', apparatus: ['Rope Mallakhamb'], confirmDuplicate: 'true' }],
    guardianConsent: 'false',
  }),
  ad('save: nothing but the registered rows', 'PUT', draft(1), { rows: [] }),
];

// walkinexcel.js imports into this seed's drafts
module.exports = { seed };

if (require.main === module) recordSteps({
  label: 'walkinsave',
  script: 'walkinsave.js',
  out: OUT,
  mongoPort: 27181,
  nodePort: 5153,
  db: 'twin_test_walkinsave_e2e',
  collections: ['competitions', 'walkinregistrations', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
