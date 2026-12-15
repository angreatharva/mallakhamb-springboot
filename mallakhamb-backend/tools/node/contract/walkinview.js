#!/usr/bin/env node
'use strict';
/**
 * Walk-in desk, opening and reading a form (Stage 4, walkin W3): Node's real server in production (contract/login.js's
 * settings) answering an Admin or Super Admin at /api/desk/drafts: opening (or resuming) a form, and a form with each
 * row's age, eligible groups, issues and possible existing players: contract/walkinview.json.
 *
 *   node contract/walkinview.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinview.json');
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
  s.walkinregistrations = [
    draft(1, 1, 1, 'draft', [
      row(1, 'ASHA', 'RAO', '2014-02-03', 'Female', 'Under14', ['Rope Mallakhamb'], { source: 'ocr', page: 1, rowNo: 2, writtenAgeGroup: 'Under12', confidence: { firstName: 0.9, lastName: 0.8, dateOfBirth: 0.75 } }),
      row(2, '', 'X', '', null, null, [], { dobRaw: '12/1/' }),
      row(3, 'R@VI', 'K', '2014-02-30', 'Male', 'Under14', ['pole']),
      row(4, 'ZED', 'ONE', '2030-01-01', 'Male', 'Under10', ['Pole Mallakhamb']),
      row(5, 'BABY', 'TWO', '2025-01-01', 'Male', 'Under10', ['Pole Mallakhamb']),
      row(6, 'OLD', 'BOY', '2000-01-01', 'Male', 'Above18', ['Pole Mallakhamb']),
      row(7, 'TOO', 'OLD', '2013-01-01', 'Male', 'Under10', ['Pole Mallakhamb']),
      row(8, 'PLAY', 'UP', '2017-01-01', 'Male', 'Under12', ['Hanging Mallakhamb']),
      row(9, 'YOUNG', 'ONE', '2016-01-01', 'Male', 'CustomOpen', ['Pole Mallakhamb']),
      row(10, 'GIRL', 'POLE', '2014-01-01', 'Female', 'Under14', ['Pole Mallakhamb']),
      row(11, 'NO', 'TICK', '2014-01-01', 'Female', 'Under14', []),
      row(12, 'TWIN', 'SAME', '2014-01-01', 'Female', 'Under14', ['Rope Mallakhamb']),
      row(13, 'TWIN', 'SAME', '2014-01-01', 'Female', 'Under14', ['Rope Mallakhamb']),
      row(14, 'RAVI', 'KALE', '2015-05-05', 'Male', 'Under12', ['Pole Mallakhamb']),
      row(15, 'MIRA', 'JOSHI', '2013-07-07', 'Female', 'Under14', ['Rope Mallakhamb']),
      row(16, 'OM', 'PATIL', '2016-01-01', 'Male', 'Under10', ['Pole Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(P(4)) }),
      row(17, 'SAI', 'DEV', '2014-09-09', 'Male', 'Under14', ['Pole Mallakhamb']),
      row(18, 'NEHA', 'SHAH', '2014-01-01', 'Male', 'Under14', ['Pole Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(P(6)) }),
      row(19, "RIA", "D'SOUZA", '2012-03-03', 'Female', 'Under16', ['Rope Mallakhamb']),
      row(20, 'KAI', 'LEE', '2014-04-04', 'Male', 'Under14', ['Pole Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(P(8)) }),
      row(21, 'KAI', 'LEE', '2014-04-04', 'Male', 'Under12', ['Pole Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(P(8)) }),
      row(22, 'RAVI', 'KALE', '2015-05-05', 'Male', 'Under12', ['Pole Mallakhamb'], { matchChoice: 'new' }),
      row(23, 'TARA', 'NAIR', '2014-07-06', 'Female', 'Under14', ['Rope Mallakhamb']),
      row(24, 'ASHA', 'RAO', '2014-02-03', 'Female', 'Under14', ['Rope Mallakhamb'], { player: L.oid(P(1)), loginId: 'asha.1', entered: true }),
      row(25, 'ASHA', 'RAO', '2014-02-03', 'Female', 'Under14', ['Rope Mallakhamb'], { confirmDuplicate: true }),
      row(26, 'MEERA', 'JOSHI', '2013-07-07', 'Female', 'Under14', ['Rope Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(P(1)) }),
      row(27, 'adult', 'kid', '1990-01-01', 'Female', 'Under16', ['Rope Mallakhamb'], { source: 'excel', excelRow: 7 }),
      row(29, 'ZOE', 'KIM', '2013-05-05', 'Female', 'Under14', ['Rope Mallakhamb']),
      row(30, 'LEO', 'DAS', '2014-03-03', 'Male', 'Under14', ['Pole Mallakhamb']),
      row(31, 'MAX', 'ROY', '2015-02-02', 'Male', 'Under12', ['Pole Mallakhamb']),
      row(32, 'MAX', 'ROY', '2015-02-02', 'Male', 'Under12', ['Pole Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(Q(2)) }),
      // found only through the team list (the name query cannot split "SA I")
      row(33, 'SA I', 'DEV', '2014-09-19', 'Male', 'Under14', ['Pole Mallakhamb']),
      // found only by the escaped name (the day is one digit off)
      row(34, 'RIA', "D'SOUZA", '2012-03-13', 'Female', 'Under16', ['Rope Mallakhamb']),
      row(35, 'ZED', 'NOBODY', '2014-08-08', 'Male', 'Under14', ['Pole Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(Q(9)) }),
      // a child another team holds at this level, chosen anyway
      row(28, 'RAVI', 'KALE', '2015-05-05', 'Male', 'Under12', ['Pole Mallakhamb'], { matchChoice: 'existing', matchPlayer: L.oid(P(2)) }),
    ], { imports: [{ kind: 'excel', fileName: 'kids.xlsx', rows: 1, at: L.date(L.NOW - 36e5) }], scans: [{ page: 1, pages: 4, at: L.date(L.NOW - 72e5), seconds: 3.5 }] }),
    // paid from the coach's dashboard: reading it finishes it
    draft(2, 3, 3, 'submitted', [row(30, 'LONE', 'KID', '2014-01-01', 'Male', 'Under14', ['Pole Mallakhamb'], { player: L.oid('64a0000000000000000000d2'), loginId: 'pat.two.020210', entered: true })], { guardianConsent: true, submittedAt: L.date(L.NOW - 36e5) }),
    // a coach and team since deleted
    draft(3, 9, 9, 'draft', [], { competition: L.oid(COMP) }),
    draft(4, 1, 1, 'draft', [], { competition: L.oid(COMP_B) }),
  ];
  return s;
}

const step = (actor, userType) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body ? { body } : {}) });
const ad = step('ada', 'admin');
const su = step('sam', 'superadmin');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const open = (competitionId, coachId) => ({ competitionId, coachId });
const draft = (n) => `/api/desk/drafts/${W(n)}`;

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  // ---- reading a form
  ad('get: not an id', 'GET', '/api/desk/drafts/nope'),
  ad('get: no such form', 'GET', draft(0)),
  ad('get: not my meet', 'GET', draft(4)),
  ad('get: every row checked', 'GET', draft(1)),
  ad('get: paid from the dashboard, so finished', 'GET', draft(2)),
  ad('get: coach and team gone', 'GET', draft(3)),
  // ---- opening a form
  ad('open: nothing given', 'POST', '/api/desk/drafts', {}),
  ad('open: not my meet', 'POST', '/api/desk/drafts', open(COMP_B, C(1))),
  ad('open: an ended meet is locked', 'POST', '/api/desk/drafts', open(COMP_C, C(1))),
  su('open: the Super Admin, but the window is shut', 'POST', '/api/desk/drafts', open(COMP_C, C(1))),
  ad('open: no such coach', 'POST', '/api/desk/drafts', open(COMP, '64a0000000000000000000cf')),
  ad('open: a coach with no team', 'POST', '/api/desk/drafts', open(COMP, C(4))),
  ad('open: the team is submitted', 'POST', '/api/desk/drafts', open(COMP, C(3))),
  ad('open: resumes the open form', 'POST', '/api/desk/drafts', open(COMP, C(1))),
  ad('open: entered already, a new form', 'POST', '/api/desk/drafts', open(COMP, C(2))),
  su('open: not entered yet, so entered and a new form', 'POST', '/api/desk/drafts', open(COMP, C(5))),
  su('open: again, the same form', 'POST', '/api/desk/drafts', open(COMP, C(5))),
];

recordSteps({
  label: 'walkinview',
  script: 'walkinview.js',
  out: OUT,
  mongoPort: 27180,
  nodePort: 5152,
  db: 'twin_test_walkinview_e2e',
  collections: ['competitions', 'walkinregistrations', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
