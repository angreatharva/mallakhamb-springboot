#!/usr/bin/env node
'use strict';
/**
 * Walk-in desk, submitting a form (Stage 4, walkin W4b): Node's real server in production (contract/login.js's
 * settings) answering an Admin at POST /api/desk/drafts/:draftId/submit: the refusals (rows, consent, an empty form,
 * a submitted team, the submit lock, held or stale), and a submit that registers new children, links and claims a
 * child already on record, enters every row and records namesakes: contract/walkinsubmit.json.
 *
 *   node contract/walkinsubmit.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { requireServer } = require('../lib/server');
const { TWIN_SETTINGS } = require('../twinrun/node-server');

const { encrypt } = requireServer('src/utils/security/data-encryption.util');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinsubmit.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const Q = (n) => `64a00000000000000000002${n}`;
const W = (n) => `64b1${String(n).padStart(20, '0')}`;
const DAY = 864e5;

/** data-encryption.util.js's cipher of the coach's default player password, with a fixed IV so the seed is stable. */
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
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.admins[0].competitions.push(L.oid(COMP_C));
  s.coaches[0].playerDefaultPassword = seededCipher();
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
  const child = (n, first, last, dob, gender, group, app, extra = {}) => row(n, first, last, dob, gender, group, app, extra);
  s.walkinregistrations = [
    draft(1, 1, 1, 'draft', [
      child(1, 'NEW', 'KID', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb', 'Hanging Mallakhamb']),
      // on record, on no team: linked by itself and claimed for this team at the meet's level
      child(2, 'MEERA', 'JOSHI', '2013-07-07', 'Female', 'Under14', ['Rope Mallakhamb']),
      // registered earlier from this form, not yet entered
      child(3, 'TARA', 'NAIR', '2014-06-07', 'Female', 'Under14', ['Rope Mallakhamb'], { player: L.oid(P(9)), loginId: 'tara.9' }),
      // registered and entered: nothing left to do
      child(4, 'ASHA', 'RAO', '2014-02-03', 'Female', 'Under14', ['Rope Mallakhamb'], { player: L.oid(P(1)), loginId: 'asha.1', entered: true }),
      // "a different child" over a namesake another team holds at this level, and one on another team's roster
      child(5, 'RAVI', 'KALE', '2015-05-05', 'Male', 'Under12', ['Pole Mallakhamb'], { matchChoice: 'new' }),
      child(6, 'MAX', 'ROY', '2015-02-02', 'Male', 'Under12', ['Pole Mallakhamb'], { matchChoice: 'new' }),
    ], { guardianConsent: true }),
    draft(2, 1, 1, 'draft', [child(1, 'NO', 'GENDER', '2015-01-01', null, 'Under12', ['Pole Mallakhamb']), child(2, 'OK', 'ROW', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb'])], { guardianConsent: true }),
    draft(3, 1, 1, 'draft', [child(1, 'NO', 'CONSENT', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb'])]),
    draft(4, 1, 1, 'draft', []),
    draft(5, 1, 1, 'submitted', [], { submittedAt: L.date(L.NOW - 36e5) }),
    draft(6, 1, 1, 'draft', [child(1, 'BUSY', 'LOCK', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb'])], { guardianConsent: true, submitLockedAt: L.date(L.NOW - 30e3) }),
    draft(7, 2, 2, 'draft', [child(1, 'STALE', 'LOCK', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb'])], { guardianConsent: true, submitLockedAt: L.date(L.NOW - 5 * 60e3) }),
    draft(8, 3, 3, 'draft', [child(1, 'LATE', 'KID', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb'])], { guardianConsent: true }),
    draft(9, 1, 1, 'paid', [], { paidAt: L.date(L.NOW - 36e5) }),
    // a form that came from a sheet: its Player IDs go to the coach in ONE mail, not one each
    draft(10, 1, 1, 'draft', [
      child(1, 'EXCEL', 'ONE', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb'], { source: 'excel' }),
      child(2, 'EXCEL', 'TWO', '2015-02-02', 'Female', 'Under12', ['Rope Mallakhamb'], { source: 'excel' }),
    ], { guardianConsent: true }),
  ];
  return s;
}

const step = (actor, userType) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body ? { body } : {}) });
const ad = step('ada', 'admin');
const su = step('sam', 'superadmin');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const submit = (n) => `/api/desk/drafts/${W(n)}/submit`;

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  ad('submit: not an id', 'POST', '/api/desk/drafts/nope/submit'),
  ad('submit: no such form', 'POST', '/api/desk/drafts/64b100000000000000000000/submit'),
  ad('submit: paid already', 'POST', submit(9)),
  ad('submit: no players', 'POST', submit(4)),
  ad('submit: no guardian consent', 'POST', submit(3)),
  ad('submit: rows marked in red', 'POST', submit(2)),
  ad('submit: the team is submitted', 'POST', submit(8)),
  ad('submit: another screen is submitting', 'POST', submit(6)),
  ad('submit: a stale lock, but the coach has no default password', 'POST', submit(7)),
  ad('submit: submitted already, the form as it is', 'POST', submit(5)),
  ad('submit: registers, links, enters', 'POST', submit(1)),
  ad('submit: again, nothing more', 'POST', submit(1)),
  ad('submit: a form from a sheet (one mail to the coach with every Player ID)', 'POST', submit(10)),
];

recordSteps({
  label: 'walkinsubmit',
  script: 'walkinsubmit.js',
  out: OUT,
  mongoPort: 27182,
  nodePort: 5154,
  db: 'twin_test_walkinsubmit_e2e',
  collections: ['competitions', 'walkinregistrations', 'auditlogs', 'players', 'e2e_outbox', 'emailsendlogs'],
  unorderedDocs: ['emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true' },
  seed: seed(),
  steps: STEPS,
  settle: (st) => (/submit$/.test(st.path) ? 300 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
