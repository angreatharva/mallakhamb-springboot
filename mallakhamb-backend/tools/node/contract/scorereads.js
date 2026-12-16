#!/usr/bin/env node
'use strict';
/**
 * Score reads oracle (Stage 4 wave 4c, scoring SC1): Node's real server in production (contract/login.js's settings)
 * answering admin.controller.js getTeamScores and getIndividualScores on the admin's routes, the judges' team route
 * and the Super Admin's two: contract/scorereads.json.
 *
 * The scoring sheet (a category's submitted teams with their score rows, total and latest sheet's metadata) and the
 * results board (each athlete's rows, a still-scoring row's computed breakdown, ranked within its apparatus, a
 * recorded lucky draw applied).
 *
 *   node contract/scorereads.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'scorereads.json');
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const COMP_A = '64c0000000000000000000ca'; // the judge's meet in login.js
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const GONE = '64a00000000000000000ee01';
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.coaches.push({ _id: L.oid(C2), firstName: 'Dee', lastName: 'Coach', email: 'dee@x.io', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) });
  const team = (n, name, coach) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers', C1), team(2, 'Hawks', C1), team(3, 'Draft', C1)]; // team 4's document is gone
  const kid = (n, first, gender, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Kid', emailType: 'self', email: `${first.toLowerCase()}@x.io`, gender,
    dateOfBirth: L.date(Date.parse('2013-05-06')), isActive: true, levelTeams: [], ...at(DAY), ...extra,
  });
  s.players = [...s.players, kid(1, 'Pia', 'Male', { ageGroup: 'Under16', stateUnit: 'Pune' }), kid(2, 'Pat', 'Male'), kid(3, 'Raj', 'Male'), kid(4, 'Ria', 'Male'), kid(5, 'Om', 'Male'), kid(6, 'Ned', 'Male'), kid(7, 'Uma', 'Female')];
  const place = (p, ageGroup, gender) => ({ player: L.oid(p), ageGroup, gender });
  const entry = (t, coach, players, extra = {}) => ({ team: L.oid(tid(t)), coach: L.oid(coach), players, isSubmitted: true, paymentStatus: 'completed', isActive: true, ...extra });
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'], admins: [], ageGroups: [], customAgeGroups: [],
    isDeleted: false, ...at(DAY),
    registeredTeams: [
      entry(1, C1, [place(pid(1), 'Under14', 'Male'), place(pid(2), 'Under14', 'Male'), place(pid(7), 'Under12', 'Female'), { player: L.oid(GONE), gender: 'Male' }]),
      entry(2, C2, [place(pid(3), 'Under14', 'Male'), place(pid(4), 'Under14', 'Male')]),
      entry(3, C1, [place(pid(5), 'Under14', 'Male')], { isSubmitted: false }),
      entry(4, C2, [place(pid(6), 'Under14', 'Male')]),
    ],
  }];
  const score = (n, gender, ageGroup, type, team, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000a${n}`), competition: L.oid(COMP), gender, ageGroup, competitionType: type, teamId: L.oid(tid(team)), playerScores, isLocked: false, ...at(DAY), ...extra,
  });
  const ps = (p, apparatus, extra) => ({ playerId: L.oid(pid(p)), playerName: `P${p}`, apparatus, ...extra });
  const level = { finalScore: 9.5, averageMarks: 9.5, judgeScores: { seniorJudge: 9.5, judge1: 9.5, judge2: 9.5, judge3: 9.5 }, panelSize: 3, time: '1:30', isFinalized: true };
  s.scores = [
    score(1, 'Male', 'Under14', 'Competition I', 1, [
      ps(1, 'Pole Mallakhamb', { isFinalized: true, finalScore: 9.1, averageMarks: 9.1 }),
      ps(2, 'Pole Mallakhamb', { judgeScores: { seniorJudge: 8, judge1: 7, judge2: 8, judge3: 7.5 }, panelSize: 3, deduction: 0.5, otherDeduction: '0.25' }),
      ps(1, 'Rope Mallakhamb', { isFinalized: true, finalScore: 8, averageMarks: 8 }),
    ], { ...at(DAY), updatedAt: L.date(L.NOW - DAY / 2), timeKeeper: 'Tim', scorer: 'Sue', remarks: 'ok', lockedApparatus: ['Pole Mallakhamb'] }),
    score(3, 'Male', 'Under14', 'Competition I', 2, [
      ps(3, 'Pole Mallakhamb', { isFinalized: true, finalScore: 9.1, averageMarks: 9.1 }),
      ps(4, 'Pole Mallakhamb', { isFinalized: true, isAbsent: true, finalScore: 0 }),
      { playerName: 'nobody', apparatus: 'Pole Mallakhamb', finalScore: 3 },
      // a stored final kept; panelSize 0 counts the marks
      ps(3, 'Rope Mallakhamb', { finalScore: 6, panelSize: 0, judgeScores: { seniorJudge: 8, judge1: 7, judge2: 7.5, judge3: 8, judge4: 7.25 } }),
    ], { isLocked: true }),
    // no updatedAt: the newest sheet by its createdAt
    score(4, 'Male', 'Under14', 'Competition II', 1, [ps(1, 'Pole Mallakhamb', level)], { createdAt: L.date(L.NOW), updatedAt: undefined }),
    score(5, 'Male', 'Under14', 'Competition II', 2, [ps(3, 'Pole Mallakhamb', level), ps(4, 'Rope Mallakhamb', { ...level, finalScore: 9 })]),
    score(6, 'Female', 'Under12', 'Competition I', 1, [ps(7, 'Rope Mallakhamb', { judgeScores: { seniorJudge: 0 } })]),
    score(7, 'Male', 'Under14', 'Competition I', 4, [ps(6, 'Pole Mallakhamb', { finalScore: 7, averageMarks: 7.5 })]),
  ];
  const draw = (n, gender, apparatus, order) => ({
    _id: L.oid(`64d0000000000000000000b${n}`), competition: L.oid(COMP), gender, ageGroup: 'Under14', competitionType: 'competition_2', apparatus, groupKey: `g${n}`,
    order: order.map((p) => L.oid(pid(p))), tiedScore: 9.5, notes: '', recordedBy: null, ...at(DAY),
  });
  s.judgeassignments.push({ _id: L.oid('64e00000000000000000ac01'), judgeAccount: L.oid('64a0000000000000000000b1'), competition: L.oid(COMP), competitionTypes: ['competition_1'], gender: 'Male', ageGroup: 'Under14', judgeNo: 1, judgeType: 'Senior Judge', isActive: true, ...at(DAY) });
  s.tiebreakdraws = [draw(1, 'Male', 'Pole Mallakhamb', [3, 1]), draw(2, 'Female', 'Pole Mallakhamb', [1, 3]), { ...draw(3, 'Male', 'Pole Mallakhamb', [1, 3]), competitionType: 'competition_1' }];
  return s;
}

const ad = (name, p) => ({ name, actor: 'admin', method: 'GET', path: p, userType: 'admin' });
const sa = (name, p) => ({ name, actor: 'super', method: 'GET', path: p, userType: 'superadmin' });
const jd = (name, p) => ({ name, actor: 'judge', method: 'GET', path: p, userType: 'judge' });
const q = (rest = '') => `?competitionId=${COMP}${rest}`;
const TEAM = '/api/admin/scores/team';
const IND = '/api/admin/scores/individual';

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'judge: signs in', actor: 'judge', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  // ---- the scoring sheet
  ad('team: no age group', `${TEAM}${q()}`),
  ad('team: a bad age group', `${TEAM}${q('&ageGroup=Under99x')}`),
  ad('team: a category, every sheet', `${TEAM}${q('&gender=Male&ageGroup=%20Under14%20')}`),
  ad('team: Competition I by slug', `${TEAM}${q('&gender=Male&ageGroup=Under14&competitionType=competition_1')}`),
  ad('team: Competition II by display name', `${TEAM}${q('&gender=Male&ageGroup=Under14&competitionType=Competition%20II')}`),
  ad('team: one apparatus', `${TEAM}${q('&gender=Male&ageGroup=Under14&competitionType=competition_1&apparatus=Rope%20Mallakhamb')}`),
  ad('team: one team', `${TEAM}${q(`&gender=Male&ageGroup=Under14&teamId=${tid(2)}`)}`),
  ad('team: a teamId that is not an id is ignored', `${TEAM}${q('&gender=Male&ageGroup=Under14&teamId=nope')}`),
  ad('team: a team not entered', `${TEAM}${q(`&ageGroup=Under14&teamId=${tid(3)}`)}`),
  ad('team: no gender', `${TEAM}${q('&ageGroup=Under12')}`),
  ad('team: nobody in the category', `${TEAM}${q('&gender=Female&ageGroup=Under16')}`),
  jd('team: a judge, another meet in the token', `/api/judge/scores/team?gender=Male&ageGroup=Under14`),
  { name: 'judge: switches to the meet', actor: 'judge', method: 'PUT', path: `/api/judge/competition/${COMP}/set`, userType: 'judge' },
  jd('team: a judge, the token\'s meet', `/api/judge/scores/team?gender=Male&ageGroup=Under14`),
  jd('team: a judge, another meet named in the query', `/api/judge/scores/team?competitionId=${COMP_A}&gender=Male&ageGroup=Under14&competitionType=competition_1`),
  sa('team: Super Admin, no age group needed', `/api/superadmin/scores/team${q('&gender=Male')}`),
  sa('team: Super Admin, no meet', '/api/superadmin/scores/team?gender=Male&ageGroup=Under14'),
  // ---- the results board
  ad('individual: no age group', `${IND}${q()}`),
  ad('individual: Competition I, ranked per apparatus', `${IND}${q('&gender=Male&ageGroup=Under14&competitionType=competition_1')}`),
  ad('individual: Competition II, the lucky draw applied', `${IND}${q('&gender=Male&ageGroup=Under14&competitionType=competition_2')}`),
  ad('individual: no type, every sheet (ranked as Competition II)', `${IND}${q('&gender=Male&ageGroup=Under14')}`),
  ad('individual: one apparatus', `${IND}${q('&gender=Male&ageGroup=Under14&competitionType=competition_2&apparatus=Rope%20Mallakhamb')}`),
  ad('individual: no gender', `${IND}${q('&ageGroup=Under12')}`),
  sa('individual: Super Admin', `/api/superadmin/scores/individual${q('&gender=Male&ageGroup=Under14&competitionType=Competition%20II')}`),
  sa('individual: Super Admin, nothing named', '/api/superadmin/scores/individual'),
  // ---- the guards
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach: refused', actor: 'coach', method: 'GET', path: `${TEAM}${q('&ageGroup=Under14')}`, userType: 'coach' },
];

recordSteps({
  label: 'scorereads',
  script: 'scorereads.js',
  out: OUT,
  mongoPort: 27201,
  nodePort: 5174,
  db: 'twin_test_scorereads_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
