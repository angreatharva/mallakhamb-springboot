#!/usr/bin/env node
'use strict';
/**
 * The coach's paper form (Stage 4, walkin W6): Node's real server in production (contract/login.js's settings,
 * COACH_PAPER_FORM_ENABLED=true) answering a coach at /api/coaches/paper-form/draft...: the page's load (the newest
 * unfinished form and whether the squad is submitted), opening or resuming a form, reading, saving rows, submitting,
 * the slip and discarding, through the desk's service with the coach as the actor: contract/walkinpaper.json.
 *
 *   node contract/walkinpaper.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { requireServer } = require('../lib/server');
const { TWIN_SETTINGS } = require('../twinrun/node-server');

const { encrypt } = requireServer('src/utils/security/data-encryption.util');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkinpaper.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const Q = (n) => `64a00000000000000000002${n}`;
const W = (n) => `64b10000000000000000000${n}`;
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
  // a co-coach of Tigers with no team of their own acts as Tigers' coach
  s.coaches.push(coach(6, 'Coco'));
  s.teams.find((t) => t._id.$oid === T(1)).coCoaches = [L.oid(C(6))];
  s.walkinregistrations = [
    draft(1, 1, 1, 'draft', [child(1, 'NEW', 'KID', '2015-01-01', 'Male', 'Under12', ['Pole Mallakhamb', 'Hanging Mallakhamb'])], { guardianConsent: true }),
    // another coach's form
    draft(2, 2, 2, 'draft', []),
    // an older submitted form of the same coach: the page loads the newer one
    draft(4, 1, 1, 'submitted', [], { submittedAt: L.date(L.NOW - 2 * DAY), updatedAt: L.date(L.NOW - 2 * DAY) }),
    // newer, but at another meet
    draft(5, 1, 1, 'draft', [], { competition: L.oid(COMP_B), updatedAt: L.date(L.NOW - 1000) }),
    // the submitted squad's own submitted form, its newest
    draft(6, 3, 3, 'submitted', [], { submittedAt: L.date(L.NOW - DAY) }),
  ];
  return s;
}

const step = (actor, userType, meet = COMP) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(meet ? { sendHeaders: { 'x-competition-id': meet } } : {}), ...(body ? { body } : {}) });
const cy = step('cy', 'coach');
const cyNoMeet = step('cy', 'coach', null);
const cyEnded = step('cy', 'coach', COMP_C);
const cyra = step('cyra', 'coach');
const coco = step('coco', 'coach');
const ad = step('ada', 'admin');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const form = (n, rest = '') => `/api/coaches/paper-form/draft/${W(n)}${rest}`;
const FORM = '/api/coaches/paper-form/draft';
const row = (firstName, extra = {}) => ({ firstName, lastName: 'KID', dateOfBirth: '2015-01-01', gender: 'Male', ageGroup: 'Under12', apparatus: ['Pole Mallakhamb'], ...extra });

const STEPS = [
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  signIn('cyra', L.P.coach, 'c3@x.test', 'Coach-Pass-1'),
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('coco', L.P.coach, 'c6@x.test', 'Coach-Pass-1'),
  // ---- the page's load
  cy('current: the newest unfinished form', 'GET', FORM),
  cyNoMeet('current: no competition chosen', 'GET', FORM),
  cyra('current: a submitted form, the squad is submitted', 'GET', FORM),
  coco("current: a co-coach sees the team coach's form", 'GET', FORM),
  ad('current: an admin is not a coach', 'GET', FORM),
  // ---- reading
  cy('get: not an id', 'GET', '/api/coaches/paper-form/draft/nope'),
  cy("get: another coach's form", 'GET', form(2)),
  cy('get: my form', 'GET', form(1)),
  // ---- opening
  cy('open: resumes the open form', 'POST', FORM, {}),
  cyra('open: the squad is submitted', 'POST', FORM, {}),
  cyEnded('open: the meet has ended', 'POST', FORM, {}),
  // ---- rows, submit, slip
  cy('rows: a row without a name', 'PUT', form(1, '/rows'), { rows: [row('')] }),
  cy('rows: saved', 'PUT', form(1, '/rows'), { rows: [row('NEW'), row('SECOND', { ageGroup: 'Under14', dateOfBirth: '2013-03-03' })], guardianConsent: true }),
  cy("submit: another coach's form", 'POST', form(2, '/submit'), {}),
  cy('submit: registered and entered', 'POST', form(1, '/submit'), {}),
  cy('slip: my form', 'GET', form(1, '/slip')),
  // ---- discarding
  cy('cancel: a submitted form', 'DELETE', form(4)),
  cy('cancel: a form at another meet', 'DELETE', form(5)),
  cy('cancel: not an id', 'DELETE', '/api/coaches/paper-form/draft/nope'),
];

recordSteps({
  label: 'walkinpaper',
  script: 'walkinpaper.js',
  out: OUT,
  mongoPort: 27186,
  nodePort: 5159,
  db: 'twin_test_walkinpaper_e2e',
  collections: ['competitions', 'walkinregistrations', 'auditlogs', 'players'],
  seed: seed(),
  nodeEnv: { COACH_PAPER_FORM_ENABLED: 'true' },
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
