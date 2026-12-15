#!/usr/bin/env node
'use strict';
/**
 * Submitted teams oracle (Stage 4 wave 4b, registration R3b): Node's real server in production (contract/login.js's
 * settings) answering admin.controller.js getSubmittedTeams on its four routes, GET /api/admin/teams/submitted,
 * /api/public/submitted-teams (judges too), /api/superadmin/teams/submitted and /api/superadmin/submitted-teams:
 * contract/submitted.json.
 *
 * A meet's submitted, active entries in a category, each athlete with the scoring state the judge dashboard reads
 * (finalized, absent, the final to show, scored at all), worked out from the category's score documents.
 *
 *   node contract/submitted.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'submitted.json');
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const C9 = '64a0000000000000000000c9'; // no such coach
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.coaches.push({ _id: L.oid(C2), firstName: 'Dee', lastName: '', email: 'dee@x.io', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) });
  const team = (n, name, coach, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY), ...extra });
  s.teams = [
    team(1, 'Tigers', C1, { description: 'Pune club' }),
    team(2, 'Hawks', C1), // the entry names C2: the entry's coach wins
    team(3, 'Draft', C1),
    team(4, 'Withdrawn', C2),
    team(5, 'Stringly', C2),
    team(7, 'Owls', C2, { stateUnit: 'MH' }),
  ];
  const kid = (n, first, gender, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Kid', loginId: `${first.toLowerCase()}.kid.010110`, emailType: 'self', email: `${first.toLowerCase()}@x.io`, gender,
    dateOfBirth: L.date(Date.parse('2013-05-06')), password: L.hash(`Player-Pass-${n}`), isActive: true, levelTeams: [], ...at(DAY), ...extra,
  });
  s.players = [
    ...s.players,
    kid(1, 'Pia', 'Male', { stateUnit: 'Pune', registrationNumber: 'R-1', ageGroup: 'Under14' }),
    kid(2, 'Pat', 'Male'),
    kid(3, 'Raj', 'Male', { isActive: false }),
    kid(4, 'Ria', 'Male'),
    kid(5, 'Om', 'Female'),
    kid(6, 'Ned', 'Male'),
    kid(7, 'Uma', 'Female'),
    kid(8, 'Ola', 'Male'),
    kid(9, 'Ivy', 'Female'),
  ];
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const place = (p, ageGroup, gender, extra = {}) => ({ _id: sid(), player: L.oid(p), ageGroup, gender, ...extra });
  const entry = (t, coach, players, extra = {}) => ({ _id: sid(), team: L.oid(tid(t)), ...(coach ? { coach: L.oid(coach) } : {}), players, isSubmitted: true, submittedAt: L.date(L.NOW - DAY), paymentStatus: 'completed', isActive: true, ...extra });
  const comp = {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'], admins: [], ageGroups: [], customAgeGroups: [],
    playerFee: 500, isDeleted: false, ...at(DAY),
    registeredTeams: [
      entry(1, C1, [
        place(pid(1), 'Under14', 'Male', { apparatus: { competition_1: ['Pole Mallakhamb'], competition_2: ['Pole Mallakhamb'] } }),
        place(pid(2), 'Under14', 'Male', { apparatus: ['Rope Mallakhamb'] }),
        place(pid(7), 'Under12', 'Female', { apparatus: 'Pole Mallakhamb' }),
        place(pid(8), 'Under14', 'Male', { apparatus: { competition_1: ['Rope Mallakhamb'] } }), // not in the final
      ]),
      entry(2, C2, [
        place(pid(3), 'Under14', 'Male', { apparatus: { competition_1: ['Pole Mallakhamb', 'Rope Mallakhamb'] } }),
        place(pid(4), 'Under14', 'Male'),
        place(pid(6), 'Under14', 'Male'),
        place('64a00000000000000000ee01', 'Under14', 'Male'), // the athlete's account was removed
      ], { isActive: undefined, submittedAt: undefined }),
      entry(3, C1, [place(pid(9), 'Under14', 'Female')], { isSubmitted: false }),
      entry(4, C2, [place(pid(9), 'Under14', 'Female')], { isActive: false }),
      entry(5, C2, [place(pid(9), 'Under14', 'Female')], { isSubmitted: 'true' }),
      entry(6, C9, [place(pid(5), 'Under16', 'Female')], { paymentStatus: 'pending' }), // no such team, no such coach
      entry(7, null, [place(pid(9), 'Under14', 'Female')]), // no coach on the entry: the team's
    ],
  };
  delete comp.registeredTeams[1].isActive;
  delete comp.registeredTeams[1].submittedAt;
  s.competitions = [...s.competitions, comp];
  const score = (n, gender, ageGroup, type, team, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000a${n}`), competition: L.oid(COMP), gender, ageGroup, competitionType: type, teamId: L.oid(tid(team)), playerScores, isLocked: false, ...at(DAY), ...extra,
  });
  const ps = (p, extra) => ({ playerId: L.oid(pid(p)), playerName: 'x', ...extra });
  s.scores = [
    score(1, 'Male', 'Under14', 'Competition I', 1, [
      ps(1, { isFinalized: true, finalScore: 9.1, finalizedAt: L.date(L.NOW - 3600e3) }),
      ps(2, { isFinalized: true, finalScore: 0, averageMarks: 8.5, deduction: 0.3, otherDeduction: '0.2' }),
    ]),
    score(2, 'Male', 'Under14', 'Competition I', 2, [
      ps(3, { finalScore: 0, judgeScores: { seniorJudge: 9, judge1: 7, judge2: 8, judge3: 7.5 }, panelSize: 3, deduction: 1 }),
      ps(4, { isFinalized: true, isAbsent: true, finalScore: 7 }),
      ps(6, { judgeScores: { seniorJudge: 8, judge1: 7, judge2: 7.5, judge3: 8, judge4: 7.25 } }),
    ], { isLocked: true }),
    score(3, 'Female', 'Under14', 'Competition I', 7, [
      ps(9, { judgeSlips: [{ judgeRole: 'Judge 1', marks: 5 }] }),
    ]),
    score(4, 'Male', 'Under14', 'Competition II', 1, [
      ps(1, { isFinalized: true, finalScore: 9.5 }),
    ]),
    score(5, 'Female', 'Under12', 'Competition I', 1, [
      ps(7, { judgeScores: { seniorJudge: 0 } }),
    ]),
  ];
  return s;
}

const ad = (name, p) => ({ name, actor: 'admin', method: 'GET', path: p, userType: 'admin' });
const sa = (name, p) => ({ name, actor: 'super', method: 'GET', path: p, userType: 'superadmin' });
const jd = (name, p) => ({ name, actor: 'judge', method: 'GET', path: p, userType: 'judge' });
const A = '/api/admin/teams/submitted';
const q = (rest = '') => `?competitionId=${COMP}${rest}`;

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'judge: signs in', actor: 'judge', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  ad('admin: every submitted entry', `${A}${q()}`),
  ad('admin: a category', `${A}${q('&gender=Male&ageGroup=Under14')}`),
  ad('admin: a category in Competition I', `${A}${q('&gender=Male&ageGroup=Under14&competitionType=competition_1')}`),
  ad('admin: the Competition II final', `${A}${q('&gender=Male&ageGroup=Under14&competitionType=competition_2')}`),
  ad('admin: Competition II by display name', `${A}${q('&gender=Male&ageGroup=Under14&competitionType=Competition%20II')}`),
  ad('admin: an apparatus', `${A}${q('&apparatus=Rope%20Mallakhamb')}`),
  ad('admin: an apparatus in a competition', `${A}${q('&competitionType=competition_1&apparatus=Pole%20Mallakhamb')}`),
  ad('admin: All ages', `${A}${q('&gender=Male&ageGroup=AllAges')}`),
  ad('admin: a category with nobody', `${A}${q('&gender=Female&ageGroup=Under18')}`),
  ad('admin: Female, every age', `${A}${q('&gender=Female')}`),
  jd('judge: a category', `/api/public/submitted-teams?competition=${COMP}&gender=Male&ageGroup=Under14`),
  jd('judge: no meet named (their first seat\'s)', '/api/public/submitted-teams?gender=Male&ageGroup=Under14'),
  { name: 'anonymous: refused', actor: 'nobody', method: 'GET', path: `/api/public/submitted-teams?competition=${COMP}` },
  sa('super: teams/submitted', `/api/superadmin/teams/submitted?competition=${COMP}&gender=Male`),
  sa('super: the alias', `/api/superadmin/submitted-teams?competitionId=${COMP}&ageGroup=Under12`),
  sa('super: no meet', '/api/superadmin/submitted-teams'),
  ad('admin: refused the Super Admin route', `/api/superadmin/teams/submitted?competition=${COMP}`),
];

recordSteps({
  label: 'submitted',
  script: 'submitted.js',
  out: OUT,
  mongoPort: 27171,
  nodePort: 5143,
  db: 'twin_test_submitted_e2e',
  collections: ['competitions'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
