#!/usr/bin/env node
'use strict';
/**
 * Super Admin score corrections oracle (Stage 4 wave 4c, scoring SC5): Node's real server in production
 * (contract/login.js's settings) answering /api/superadmin/fix/scores (list, correct a row, unlock an athlete for the
 * judges; score-correction.service.js): contract/scorefix.json.
 *
 * The list's filters, team names and order; a correction's every refusal, a slip edit and a total edit recomputed by
 * the engine and saved, each a correction in auditlogs; a Competition I correction names the finals already started
 * (the meet runs legacy finals, so nothing is recomputed); the unlock through the Scoring page's own change.
 *
 *   node contract/scorefix.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps, watcher } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'scorefix.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca';
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const sid = (n) => `64d00000000000000000000${n}`;
const rid = (n) => `64d0000000000000000100${n}`;
const DAY = 864e5;
const F = '/api/superadmin/fix/scores';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.teams = [
    { _id: L.oid(tid(1)), name: 'Tigers', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(DAY) },
    { _id: L.oid(tid(2)), name: 'Hawks', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(DAY) },
  ];
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing', legacyFinals: true,
    startDate: L.date(L.NOW - 9 * DAY), endDate: L.date(L.NOW - 2 * DAY), competitionTypes: ['competition_1', 'competition_2'],
    admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, registeredTeams: [], ...at(DAY),
  }];
  const slip = (n, judgeRole, d, c, e, b) => ({ _id: L.oid(`64d00000000000000002000${n}`), judgeRole, difficultyScore: d, combinationScore: c, executionScore: e, bonusScore: b, total: d + c + e + b, editCount: 0 });
  const sheet = (n, competition, gender, ageGroup, competitionType, team, playerScores) => ({
    _id: L.oid(sid(n)), competition: L.oid(competition), gender, ageGroup, competitionType, teamId: L.oid(team), playerScores, isLocked: false, lockedApparatus: [], ...at(DAY),
  });
  s.scores = [
    sheet(1, COMP, 'Male', 'Under14', 'Competition I', tid(1), [
      { _id: L.oid(rid(11)), playerId: L.oid(pid(1)), playerName: 'P1', apparatus: 'Pole Mallakhamb', time: '1:20', panelSize: 4,
        judgeScores: { seniorJudge: 8, judge1: 7.5, judge2: 8, judge3: 7.75 },
        judgeSlips: [slip(1, 'SR_JUDGE', 3, 1.5, 3.5, 0), slip(2, 'J1', 2.5, 1.5, 3.5, 0)],
        averageMarks: 7.875, deduction: 0, otherDeduction: 0, finalScore: 7.875, isFinalized: true, finalizedAt: L.date(L.NOW - DAY) },
      { _id: L.oid(rid(12)), playerId: L.oid(pid(2)), playerName: 'P2', apparatus: 'Rope Mallakhamb', panelSize: 3,
        judgeScores: { seniorJudge: 7, judge1: 7, judge2: 7 }, averageMarks: 7, deduction: 0, otherDeduction: 0, finalScore: 7 },
    ]),
    sheet(2, COMP, 'Female', 'Under12', 'Competition II', tid(2), [
      { _id: L.oid(rid(21)), playerId: L.oid(pid(3)), playerName: 'P(3) Zed', apparatus: 'Pole Mallakhamb', panelSize: 3,
        judgeScores: { seniorJudge: 9, judge1: 9, judge2: 9 }, averageMarks: 9, finalScore: 9 },
    ]),
    sheet(3, COMP, 'Male', 'Under14', 'Competition I', tid(9), [
      { _id: L.oid(rid(31)), playerId: L.oid(pid(4)), playerName: 'P4', apparatus: 'Pole Mallakhamb', judgeScores: { seniorJudge: 9.5 }, finalScore: 9.5 },
    ]),
    sheet(4, COMP_A, 'Male', 'Under14', 'Competition I', tid(1), [
      { _id: L.oid(rid(41)), playerId: L.oid(pid(5)), playerName: 'P5', apparatus: 'Pole Mallakhamb', finalScore: 5 },
    ]),
  ];
  const q = (n, gender, ageGroup, extra) => ({
    _id: L.oid(`64d0000000000000000000c${n}`), competition: L.oid(COMP), competitionType: 'competition_2', gender, ageGroup, apparatus: null, status: 'waiting',
    qualifiers: [], tied: [], skipped: [], slices: [], waitingFor: [], withdrawn: [], drawOrders: [], computedAt: null, finalizedAt: null, finalizedBy: null,
    frozenAt: null, staleSince: null, staleNote: '', ...at(DAY), ...extra,
  });
  s.qualifications = [
    q(1, 'Male', 'Under14', { frozenAt: L.date(L.NOW - DAY) }),
    q(2, 'Male', 'Under12', { finalizedAt: L.date(L.NOW - DAY) }),
    q(3, 'Male', 'Under10', {}),
    q(4, 'Female', 'Under12', { frozenAt: L.date(L.NOW - DAY) }),
  ];
  return s;
}

const UA = { 'User-Agent': 'twinrun-scores/1', 'X-Forwarded-For': '203.0.113.7' };
const get = (name, query) => ({ name, actor: 'super', method: 'GET', path: `${F}${query}`, userType: 'superadmin' });
const post = (name, p, body) => ({ name, actor: 'super', method: 'POST', path: `${F}/${p}`, userType: 'superadmin', sendHeaders: UA, body });
const fix = (name, sheetN, rowN, body) => post(name, `${sid(sheetN)}/rows/${rid(rowN)}`, body);
const why = 'Typed in wrong';

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  // a super admin's socket that watches the broadcasts (Stage 5)
  ...watcher('super', 'watch', [['Male', 'Under14', 'competition_1'], ['Female', 'Under12', 'competition_2']], [COMP]),
  // ---- the list
  get('list: no meet', ''),
  get('list: a bad team', `?competitionId=${COMP}&teamId=nope`),
  get('list: the whole meet', `?competitionId=${COMP}`),
  get('list: one category', `?competitionId=${COMP}&gender=Male&ageGroup=Under14&competitionType=Competition%20I`),
  get('list: one team', `?competitionId=${COMP}&teamId=${tid(2)}`),
  get('list: a name with regex characters', `?competitionId=${COMP}&q=p(3`),
  { name: 'admin: refused', actor: 'admin', method: 'GET', path: `${F}?competitionId=${COMP}`, userType: 'admin' },
  // ---- a correction's refusals
  post('correct: a bad row id', `${sid(1)}/rows/nope`, { reason: why }),
  fix('correct: no reason', 1, 11, { time: 80 }),
  post('correct: no such sheet', `${sid(9)}/rows/${rid(11)}`, { reason: why, time: 80 }),
  fix('correct: no such row', 1, 21, { reason: why, time: 80 }),
  fix('correct: no such slip', 1, 11, { reason: why, slips: [{ judgeRole: 'J4', executionScore: 3 }] }),
  fix('correct: a section over its ceiling', 1, 11, { reason: why, slips: [{ judgeRole: 'J1', difficultyScore: 4 }] }),
  fix('correct: execution off the 0.05 step', 1, 11, { reason: why, slips: [{ judgeRole: 'J1', executionScore: 3.33 }] }),
  fix('correct: a bonus that is not 0 or 0.20', 1, 11, { reason: why, slips: [{ judgeRole: 'J1', bonusScore: 0.1 }] }),
  fix('correct: a total that has a slip', 1, 11, { reason: why, judgeScores: { judge1: 8 } }),
  fix('correct: a time over 600', 1, 12, { reason: why, time: 700 }),
  fix('correct: nothing to change', 1, 12, { reason: why, judgeScores: {} }),
  // ---- corrections
  fix('correct: a slip (Competition I: the finals already started)', 1, 11, { reason: why, slips: [{ judgeRole: 'J1', executionScore: 3.6, bonusScore: 0.2 }] }),
  fix('correct: a total, the time and the deductions', 1, 12, { reason: why, judgeScores: { judge2: 7.555, judge4: 6 }, time: 95, deduction: 0.123, otherDeduction: 0.5 }),
  fix('correct: the time cleared', 1, 12, { reason: why, time: null }),
  fix('correct: Competition II (no finals)', 2, 21, { reason: why, deduction: 1 }),
  get('list: after the corrections', `?competitionId=${COMP}&gender=Male`),
  // ---- the unlock
  post('unlock: no reason', `${sid(1)}/players/${pid(1)}/unlock`, {}),
  post('unlock: a bad player id', `${sid(1)}/players/nope/unlock`, { reason: why }),
  post('unlock: no such sheet', `${sid(9)}/players/${pid(1)}/unlock`, { reason: why }),
  post('unlock: the athlete on another apparatus', `${sid(1)}/players/${pid(1)}/unlock`, { reason: why, apparatus: 'Rope Mallakhamb' }),
  post('unlock: the athlete', `${sid(1)}/players/${pid(1)}/unlock`, { reason: why, apparatus: 'Pole Mallakhamb' }),
  post('unlock: no apparatus named', `${sid(2)}/players/${pid(3)}/unlock`, { reason: why }),
];

recordSteps({
  label: 'scorefix',
  script: 'scorefix.js',
  out: OUT,
  mongoPort: 27205,
  nodePort: 5178,
  db: 'twin_test_scorefix_e2e',
  collections: ['scores', 'qualifications', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
