#!/usr/bin/env node
'use strict';
/**
 * Judge stats oracle (Stage 4 wave 4d, stats ST2): Node's real server in production (contract/login.js's settings)
 * answering GET /api/stats/judge (a judge's marking insights) and /api/stats/judge-fairness (the admin judge fairness
 * board): stats.service.js getJudgeStats, getJudgeIntegrity, collectJudgeMarks: contract/judgestats.json.
 *
 * Each published mark as a deviation from the median of the rest of its panel; authorship recorded on the slip,
 * marked inferred on it, or inferred from the seat (an apparatus seat, or one for every apparatus); the leans per team
 * and for the judge's home state, flagged only on recorded marks; an outlier when the base score was applied.
 *
 *   node contract/judgestats.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'judgestats.json');
const COMP = '64c000000000000000000009'; // the admin's meet
const COMP_A = '64c0000000000000000000ca'; // login.js's National Cup
const JO = '64a0000000000000000000b1'; // stateUnit MH
const NIA = '64a0000000000000000000b2'; // no stateUnit
const IVO = '64a0000000000000000000b3';
const PEN = '64a0000000000000000000b4';
const tid = (n) => `64f0000000000000000000f${n}`;
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name, stateUnit) => ({ _id: L.oid(tid(n)), name, stateUnit, coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers', ' Mh '), team(2, 'Hawks', 'GJ'), team(3, 'Lions', 'KA'), team(5, 'Owls', 'KA')]; // team 4's document is gone
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'completed',
    startDate: L.date(L.NOW + 30 * DAY), endDate: L.date(L.NOW + 31 * DAY), isDeleted: false, ...at(40 * DAY),
  }];
  const seat = (n, account, comp, judgeType, apparatus) => ({
    _id: L.oid(`64e00000000000000000ad${String(n).padStart(2, '0')}`), judgeAccount: L.oid(account), competition: L.oid(comp), competitionTypes: ['competition_1'],
    gender: 'Male', ageGroup: 'Under14', apparatus, judgeNo: n, judgeType, isActive: true, ...at(DAY),
  });
  s.judges.find((j) => j._id.$oid === PEN).stateUnit = 'GJ';
  s.judgeassignments.push(
    seat(9, IVO, COMP, 'Judge 3', ROPE),
    seat(1, IVO, COMP, 'Senior Judge', POLE),
    seat(2, JO, COMP, 'Judge 1', POLE),
    seat(3, NIA, COMP, 'Judge 2', POLE),
    seat(4, PEN, COMP, 'Judge 3', POLE),
    // the National Cup: one seat for every apparatus
    seat(5, NIA, COMP_A, 'Judge 1', null),
    seat(6, PEN, COMP_A, 'Senior Judge', null),
    seat(7, IVO, COMP_A, 'Judge 2', null),
    { ...seat(8, JO, COMP_A, 'Scorer', null), judgeAccount: null }, // no account: never in the index
  );
  const noise = [0, 0.1, -0.1, 0.05, -0.05, 0.15, -0.15];
  const slip = (judgeRole, total, extra = {}) => ({
    judgeRole, total, difficultyScore: Math.round(total * 38) / 100, combinationScore: Math.round(total * 16) / 100, executionScore: Math.round(total * 44) / 100, bonusScore: 0, ...extra,
  });
  let rn = 0;
  const row = (p, apparatus, base, joLean, extra = {}, niaLean = 0, penLean = 0, ghost = false) => {
    const i = rn % noise.length;
    rn += 1;
    return {
      _id: L.oid(`64d000000000000000020${String(rn).padStart(3, '0')}`), playerId: L.oid(`64a00000000000000000e${String(p).padStart(3, '0')}`), playerName: `A${p}`,
      apparatus, finalScore: base, averageMarks: base, isFinalized: true, panelSize: 4,
      judgeSlips: [
        slip('SR_JUDGE', base + noise[(i + 3) % 7] / 2),
        slip('J1', Math.round((base + joLean + noise[i]) * 100) / 100, { judgeAccountId: L.oid(JO), attribution: 'recorded' }),
        slip('J2', Math.round((base + niaLean + noise[(i + 1) % 7] / 2) * 100) / 100, { judgeAccountId: L.oid(NIA), attribution: 'inferred' }),
        slip('J3', Math.round((base + penLean - noise[(i + 2) % 7] / 2) * 100) / 100),
        ...(ghost ? [slip('J4', base, { judgeAccountId: L.oid('64a0000000000000000000b9') })] : []),
        { judgeRole: 'SCORER', total: 1 },
      ],
      ...extra,
    };
  };
  let n = 0;
  const sheet = (comp, team, type, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000${String(++n).padStart(2, '0')}`), competition: L.oid(comp), gender: 'Male', ageGroup: 'Under14', competitionType: type,
    teamId: L.oid(tid(team)), playerScores, isLocked: true, lockedApparatus: [], ...at(DAY - n * 1000), ...extra,
  });
  const seven = (team, lean, from, niaLean = 0, penLean = 0, ghost = false) => [0, 1, 2, 3, 4, 5, 6].map((k) => row(from + k, POLE, 8 + k / 10, lean, {}, niaLean, penLean, ghost));
  s.scores = [
    // the National Cup: Rope slips with no account, inferred from the seat for every apparatus
    sheet(COMP_A, 1, 'Competition I', [0, 1, 2].map((k) => ({
      ...row(70 + k, ROPE, 8 + k / 5, 0),
      judgeSlips: [slip('SR_JUDGE', 8 + k / 5), slip('J1', 8.3 + k / 5), slip('J2', 7.9 + k / 5), slip('J4', 8 + k / 5)],
    }))),
    // Jo marks Tigers (home state) half a point high, everyone else a touch low
    sheet(COMP, 1, 'Competition I', [...seven(1, 0.6, 1), row(8, POLE, 8.5, 0.5, { baseScoreApplied: true })]),
    sheet(COMP, 2, 'Competition I', [...seven(2, -0.1, 20, 0.6, 0.6, true),
      // Rope: Judge 3 has no account on the slip; the Rope seat is Ivo's, not Pen's
      ...[0, 1, 2].map((k) => row(30 + k, ROPE, 8 + k / 10, 0))]),
    sheet(COMP, 3, 'Competition I', [...seven(3, -0.1, 40), row(48, POLE, 7, 0, { judgeSlips: [slip('SR_JUDGE', 7), slip('J1', 7.5, { judgeAccountId: L.oid(JO) })] })]),
    // Owls: Jo's marks swing both ways: a big mean lean, but an interval that takes in zero
    sheet(COMP, 5, 'Competition I', [1.3, -0.4, 1.4, -0.3, 1.2, -0.2].map((lean, k) => row(90 + k, POLE, 8 + k / 10, lean))),
    // a team whose document is gone; a row not Final-Submitted
    sheet(COMP, 4, 'Competition I', [row(60, POLE, 8, 2), row(62, POLE, 8.2, 2.1), row(61, POLE, 8, 2, { isFinalized: false })]),
    // not published
    sheet(COMP_A, 2, 'Competition I', [row(80, POLE, 9, 3)], { isLocked: false }),
  ];
  return s;
}

const get = (name, actor, userType, p) => ({ name, actor, method: 'GET', path: p, ...(userType ? { userType } : {}) });

const STEPS = [
  { name: 'judge: signs in', actor: 'jo', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  { name: 'second judge: signs in', actor: 'nia', method: 'POST', path: L.P.judge, body: { email: 'nopanel@x.test', password: 'Judge-Pass-2' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // ---- the judge's own pattern
  get('judge: every meet', 'jo', 'judge', '/api/stats/judge'),
  get('judge: one meet', 'jo', 'judge', `/api/stats/judge?competition=${COMP}`),
  get('judge: an empty meet is every meet', 'jo', 'judge', '/api/stats/judge?competition='),
  get('judge: a bad meet id', 'jo', 'judge', '/api/stats/judge?competition=nope'),
  get('judge: no home state, inferred marks', 'nia', 'judge', '/api/stats/judge'),
  get('judge: a meet with none of their marks', 'nia', 'judge', '/api/stats/judge?competition=64c0000000000000000000cb'),
  // ---- the fairness board
  get('admin: no meet', 'admin', 'admin', '/api/stats/judge-fairness'),
  get('admin: their meet', 'admin', 'admin', `/api/stats/judge-fairness?competition=${COMP}`),
  get('admin: a meet not theirs', 'admin', 'admin', `/api/stats/judge-fairness?competition=${COMP_A}`),
  get('admin: a bad meet id', 'admin', 'admin', '/api/stats/judge-fairness?competition=nope'),
  get('super admin: every meet', 'super', 'superadmin', '/api/stats/judge-fairness'),
  get('super admin: one meet', 'super', 'superadmin', `/api/stats/judge-fairness?competition=${COMP_A}`),
  // ---- the guards
  get('judge: refused on the board', 'jo', 'judge', '/api/stats/judge-fairness'),
  get('coach: refused', 'coach', 'coach', '/api/stats/judge'),
];

recordSteps({
  label: 'judgestats',
  script: 'judgestats.js',
  out: OUT,
  mongoPort: 27215,
  nodePort: 5188,
  db: 'twin_test_judgestats_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
