#!/usr/bin/env node
'use strict';
/**
 * Score recalculate oracle (Stage 4 wave 4c, scoring SC3): Node's real server in production (contract/login.js's
 * settings) answering admin.controller.js recalculateScores on the admin's and the Super Admin's routes:
 * contract/scorerecalc.json.
 *
 * Every sheet of the meet's age group with rows is recomputed row by row (calculation.service.js
 * calculateCompletePlayerScore) and written back whole: the rows cast by the schema (defaults filled, keys it lacks
 * dropped), with who recalculated and when.
 *
 *   node contract/scorerecalc.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'scorerecalc.json');
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const COMP_A = '64c0000000000000000000ca'; // the judge's meet in login.js
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const sid = (n) => `64d0000000000000000000a${n}`;
const C1 = '64a0000000000000000000c1';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks')];
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing', legacyFinals: true,
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'],
    admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, registeredTeams: [], ...at(DAY),
  }];
  let rowN = 0;
  const ps = (p, apparatus, extra = {}) => ({ _id: L.oid(`64d00000000000000001${String(++rowN).padStart(4, '0')}`), playerId: L.oid(pid(p)), playerName: `P${p}`, apparatus, ...extra });
  const score = (n, comp, ageGroup, type, team, playerScores, extra = {}) => ({
    _id: L.oid(sid(n)), competition: L.oid(comp), gender: 'Male', ageGroup, competitionType: type, teamId: L.oid(tid(team)), playerScores, isLocked: false, ...at(DAY), ...extra,
  });
  const five = { seniorJudge: 8, judge1: 7, judge2: 7.5, judge3: 8, judge4: 7.25 };
  s.scores = [
    score(1, COMP, 'Under14', 'Competition I', 1, [
      // five judges, the panel inferred; over time (a reference the schema does not keep); the Scorer's deduction
      ps(1, 'Pole Mallakhamb', { judgeScores: five, time: '2:10', deduction: 0.1, otherDeduction: '0.05', finalScore: 1 }),
      // no marks: a stored final kept, rounded to 3 places
      ps(2, 'Pole Mallakhamb', { finalScore: 8.45678, averageMarks: 0 }),
      // marks all 0, nothing stored
      ps(3, 'Rope Mallakhamb', { judgeScores: { seniorJudge: 0, judge1: 0, judge2: 0, judge3: 0 } }),
      // three judges named; a key the schema lacks is dropped
      ps(4, 'Rope Mallakhamb', { judgeScores: { seniorJudge: 9, judge1: 8.5, judge2: 9.25, judge3: 0, judge4: 0 }, panelSize: 3, finalScore: 2, legacyNote: 'old', isFinalized: true, judgeSlips: [{ _id: L.oid('64d000000000000000000001'), judgeRole: 'J1', editCount: 2, total: 8.5 }] }),
    ], { lockedApparatus: ['Pole Mallakhamb'], judgeDetails: { scorer: 'Sue' } }),
    score(2, COMP, 'Under14', 'Competition II', 2, [ps(5, 'Pole Mallakhamb', { judgeScores: five, panelSize: 4, time: '0:50' })], { isLocked: true }),
    // no rows: not counted, not written
    score(3, COMP, 'Under14', 'Competition I', 2, []),
    // another age group and another meet: untouched
    score(4, COMP, 'Under12', 'Competition I', 1, [ps(6, 'Pole Mallakhamb', { judgeScores: five })]),
    score(5, COMP_A, 'Under14', 'Competition I', 1, [ps(7, 'Pole Mallakhamb', { judgeScores: five })]),
  ];
  return s;
}

const post = (actor, userType) => (name, p, body) => ({ name, actor, method: 'POST', path: p, userType, ...(body === undefined ? {} : { body }) });
const ad = post('admin', 'admin');
const sa = post('super', 'superadmin');
const q = `?competitionId=${COMP}`;

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  ad('recalculate: no age group', `/api/admin/scores/recalculate${q}`, {}),
  ad('recalculate: a bad age group', `/api/admin/scores/recalculate${q}`, { ageGroup: 'Under99x' }),
  ad('recalculate: the age group in the meet', `/api/admin/scores/recalculate${q}`, { ageGroup: ' Under14 ' }),
  ad('recalculate: again (nothing changes but who and when)', `/api/admin/scores/recalculate${q}`, { ageGroup: 'Under14' }),
  ad('recalculate: an age group with no sheets', `/api/admin/scores/recalculate${q}`, { ageGroup: 'Under18' }),
  sa('recalculate: Super Admin (no meet in the request)', '/api/superadmin/scores/recalculate', { ageGroup: 'Under12' }),
  sa('recalculate: Super Admin, a meet in the query', `/api/superadmin/scores/recalculate${q}`, { ageGroup: 'Under12' }),
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach: refused', actor: 'coach', method: 'POST', path: `/api/admin/scores/recalculate${q}`, userType: 'coach', body: { ageGroup: 'Under14' } },
];

recordSteps({
  label: 'scorerecalc',
  script: 'scorerecalc.js',
  out: OUT,
  mongoPort: 27203,
  nodePort: 5176,
  db: 'twin_test_scorerecalc_e2e',
  collections: ['scores'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
