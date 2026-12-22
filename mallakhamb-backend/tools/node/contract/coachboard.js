#!/usr/bin/env node
'use strict';
/**
 * Coach dashboard and sign-up oracle (Stage 4 wave 4b, registration R2b): Node's real server in production
 * (contract/login.js's settings, email captured to e2e_outbox) answering GET /api/coaches/dashboard and
 * POST /api/coaches/players: contract/coachboard.json.
 *
 * The dashboard is the coach's entry for the meet with each athlete's details and age issue, what is paid, and the
 * fee fields the payment page prices from. The sign-up registers a player with no email onto the coach's newest team:
 * the coach is the contact, the password is the coach's default, a same-name-and-birthday player is refused unless
 * confirmed (and then only when no other team holds them at the meet's level).
 *
 *   node contract/coachboard.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'coachboard.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const C4 = '64a0000000000000000000c4';
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const coach = (id, first, email, extra = {}) => ({ _id: L.oid(id), firstName: first, lastName: 'Coach', email, password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY), ...extra });
  s.coaches.push(
    coach(C2, 'Dee', 'dee@x.io'), // no phone
    coach('64a0000000000000000000c3', 'Nora', 'nora@x.io', { phone: '9000000003' }), // no team
    coach(C4, 'Pax', 'pax@x.io', { phone: '9000000004' }), // no default password
  );
  const team = (n, name, c, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(c), coCoaches: [], isActive: true, ...at(DAY), ...extra });
  s.teams = [
    team(1, 'Tigers', C1, { description: 'Pune club' }),
    team(2, 'Hawks', C2),
    team(3, 'Lions', C4),
    team(5, 'Old Tigers', C1, { isActive: false, ...at(3 * DAY) }),
  ];
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const place = (p, ageGroup, gender, extra = {}) => ({ _id: sid(), player: L.oid(p), ageGroup, gender, ...extra });
  const meet = (n, name, level, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: 'Pune', year: 2026, status: 'upcoming', startDate: L.date(L.NOW + 5 * DAY), endDate: L.date(L.NOW + 6 * DAY),
    competitionTypes: ['competition_1'], admins: [], ageGroups: [], customAgeGroups: [], registeredTeams: [], playerFee: 500, isDeleted: false, ...at(n * 1000), ...extra,
  });
  s.competitions = [
    meet(1, 'Pune Open', 'district', {
      maxTeamSize: 6,
      apparatusFees: { 'Rope Mallakhamb': 100 },
      registrationOpenDate: L.date(L.NOW - 9 * DAY),
      feeDueDate: L.date(L.NOW + 2 * DAY),
      lateFee: 250,
      ageGroups: [{ _id: sid(), gender: 'Male', ageGroup: 'Under14' }, { _id: sid(), gender: 'Male', ageGroup: 'Under18' }, { _id: sid(), gender: 'Female', ageGroup: 'Under12' }],
      registeredTeams: [{
        _id: sid(), team: L.oid(tid(1)), coach: L.oid(C1), isSubmitted: true, paymentStatus: 'completed', paymentAmount: 1000,
        submittedAt: L.date(L.NOW - DAY), isActive: true,
        players: [
          place(pid(1), 'Under12', 'Female', { apparatus: { competition_1: [POLE] } }),
          place('64a00000000000000000ee01', 'Under14', 'Male'), // the athlete was deleted: skipped
          place(pid(5), 'Under14', 'Male'), // too old for it now: an age issue with a hint
          place(pid(6), 'Under12', 'Male'), // too old, no group offered fits: no hint
        ],
        paidEntries: [{ _id: sid(), player: L.oid(pid(1)), amount: 500, paidAt: L.date(L.NOW - DAY) }, { _id: sid(), player: L.oid(pid(5)) }],
      }],
    }),
    meet(2, 'Old Team Meet', 'state', { registeredTeams: [{ _id: sid(), team: L.oid(tid(5)), coach: L.oid(C1), players: [], isSubmitted: false, paymentStatus: 'pending', isActive: true }] }),
    meet(3, 'Bare Meet', 'district'),
  ];
  const kid = (n, first, last, gender, dob, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: last, loginId: `${first.toLowerCase()}.${last.toLowerCase()}.010110`, emailType: 'none', gender,
    dateOfBirth: L.date(Date.parse(dob)), password: L.hash(`Player-Pass-${n}`), isActive: true, levelTeams: [], ...at(DAY * (10 - n)), ...extra,
  });
  s.players = [
    ...s.players,
    kid(1, 'Pia', 'Kid', 'Female', '2015-02-03', { team: L.oid(tid(1)), email: 'pia@x.io', emailType: 'self' }),
    kid(2, 'Ana', 'Bee', 'Female', '2014-01-01', { team: L.oid(tid(2)), levelTeams: [{ level: 'district', team: L.oid(tid(2)), setAt: L.date(L.NOW - DAY), via: 'coach' }] }),
    kid(5, 'Om', 'Kid', 'Male', '2010-01-01', { team: L.oid(tid(1)) }),
    kid(6, 'Ravi', 'Kid', 'Male', '2000-01-01', { team: L.oid(tid(1)) }),
  ];
  return s;
}

const co = (name, method, p, body, actor = 'coach', extra = {}) => ({ name, actor, method, path: p, userType: 'coach', ...(body !== undefined ? { body } : {}), ...extra });
const D = (meet) => `/api/coaches/dashboard?competitionId=${meet}`;
const P = '/api/coaches/players';
const kidBody = (first, last, dob, extra = {}) => ({ firstName: first, lastName: last, dateOfBirth: dob, gender: 'Female', guardianConsent: true, ...extra });
const inMeet = (n) => ({ sendHeaders: { 'x-competition-id': mid(n) } });

const STEPS = [
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach with no team: signs in', actor: 'nora', method: 'POST', path: L.P.coach, body: { email: 'nora@x.io', password: 'Coach-Pass-2' } },
  { name: 'coach with no phone: signs in', actor: 'dee', method: 'POST', path: L.P.coach, body: { email: 'dee@x.io', password: 'Coach-Pass-2' } },
  { name: 'coach with no default password: signs in', actor: 'pax', method: 'POST', path: L.P.coach, body: { email: 'pax@x.io', password: 'Coach-Pass-2' } },
  // ---- the dashboard
  co('dashboard: a coach with no team', 'GET', D(mid(1)), undefined, 'nora'),
  co('dashboard: a meet the team is not in', 'GET', D(mid(3))),
  co('dashboard: no such meet', 'GET', D('64e00000000000000000e0ff')),
  co('dashboard: entered with a team no longer active', 'GET', D(mid(2))),
  co('dashboard: the squad, what is paid and the fees', 'GET', D(mid(1))),
  // ---- the sign-up: the checks
  co('sign-up: nothing', 'POST', P, {}),
  co('sign-up: under 18 without consent', 'POST', P, kidBody('Zed', 'Kid', '2014-03-04', { guardianConsent: false })),
  co('sign-up: confirmDuplicate not a boolean', 'POST', P, kidBody('Zed', 'Kid', '2014-03-04', { confirmDuplicate: 'maybe' })),
  co('sign-up: a coach with no team', 'POST', P, kidBody('Zed', 'Kid', '2014-03-04'), 'nora'),
  co('sign-up: a coach with no phone', 'POST', P, kidBody('Zed', 'Kid', '2014-03-04'), 'dee'),
  co('sign-up: no default password', 'POST', P, kidBody('Zed', 'Kid', '2014-03-04'), 'pax'),
  co('sign-up: a default password that cannot be read', 'POST', P, kidBody('Zed', 'Kid', '2014-03-04')),
  co('default password: set', 'PUT', '/api/coaches/player-default-password', { password: 'Kids-Pass-9', currentPassword: 'Coach-Pass-1' }),
  co('sign-up: the same name and birthday', 'POST', P, kidBody('ANA', 'bee', '2014-01-01')),
  co('sign-up: confirmed, but another team holds them at this level', 'POST', P, kidBody('Ana', 'Bee', '2014-01-01', { confirmDuplicate: true }), 'coach', inMeet(1)),
  // ---- the sign-up: the writes
  co('sign-up: a new player', 'POST', P, kidBody(' Zed ', 'O\'Kid', '2014-03-04', { gender: 'Male', guardianConsent: 'true', email: 'ignored@x.io', team: tid(2) })),
  co('sign-up: confirmed, held by no team at this level, in a meet', 'POST', P, kidBody('pia', 'kid', '2015-02-03', { confirmDuplicate: 'true' }), 'coach', inMeet(1)),
  co('sign-up: confirmed with no meet', 'POST', P, kidBody('Ana', 'Bee', '2014-01-01', { confirmDuplicate: true })),
  co('sign-up: an adult needs no consent', 'POST', P, kidBody('Max', 'Old', '1990-06-07', { guardianConsent: false })),
];

recordSteps({
  label: 'coachboard',
  script: 'coachboard.js',
  out: OUT,
  mongoPort: 27169,
  nodePort: 5141,
  db: 'twin_test_coachboard_e2e',
  collections: ['players', 'coaches', 'auditlogs', 'e2e_outbox', 'emailsendlogs'],
  unorderedDocs: ['emailsendlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 300 : 0),
  recordIndexes: true,
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
