#!/usr/bin/env node
'use strict';
/**
 * Player and coach stats oracle (Stage 4 wave 4d, stats ST1): Node's real server in production (contract/login.js's
 * settings) answering GET /api/stats/player and /api/stats/coach (stats.service.js getPlayerStats, getCoachStats):
 * contract/statsboard.json.
 *
 * Published performances only (the admin's lock or the Scorer's apparatus lock, Final-Submitted rows), each with its
 * meet, its place and field on the board, the published section averages (5, 4 and 3 seats, and none), the checklist and
 * element summaries from detailed slips, the category's averages; the athlete's headline numbers; the coach's
 * athletes and the team championship trend.
 *
 *   node contract/statsboard.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'statsboard.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca'; // login.js's National Cup (starts NOW)
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const KID = '64a0000000000000000000d1'; // Pia, Female
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.coaches.push({ _id: L.oid(C2), firstName: 'Nora', lastName: 'None', email: 'nora@x.io', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) });
  const team = (n, name, coach, extra = {}) => ({ _id: L.oid(tid(n)), name, stateUnit: 'MH', coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY), ...extra });
  s.teams = [team(1, 'Tigers', C1), team(2, 'Hawks', C1, { stateUnit: 'GJ' }), team(3, 'Old Tigers', C1, { isActive: false }), team(4, 'Owls', C2, { isActive: false })];
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'completed', maxTeamSize: 4,
    startDate: L.date(L.NOW - 30 * DAY), endDate: L.date(L.NOW - 29 * DAY), competitionTypes: ['competition_1', 'competition_2'], isDeleted: false, ...at(40 * DAY),
  }];
  const slip = (judgeRole, total, d, c, e, extra = {}) => ({ judgeRole, total, difficultyScore: d, combinationScore: c, executionScore: e, bonusScore: 0, ...extra });
  const detail = (a, b, c, checked) => ({ breakdown: { difficulty: { aClass: a, bClass: b, cClass: c }, combination: { checked } } });
  const five = [
    slip('SR_JUDGE', 9, 3.4, 1.4, 4.2), slip('J1', 8.8, 3.3, 1.4, 4.1, detail(4, 6, 1, { 1: true, 2: true })), slip('J2', 9.2, 3.5, 1.5, 4.2, detail(4, 3, 1, { 1: true, '3': true, 4: false })),
    slip('J3', 8.6, 3.2, 1.3, 4.1, detail(3, 6, 2, { 2: false })), slip('J4', 9.4, 3.6, 1.6, 4.2), { judgeRole: 'SCORER', total: 1 },
  ];
  let rn = 0;
  const row = (p, apparatus, finalScore, extra = {}) => ({
    _id: L.oid(`64d000000000000000010${String(++rn).padStart(3, '0')}`), playerId: L.oid(p), playerName: `P${p.slice(-2)}`, apparatus, finalScore,
    averageMarks: finalScore, isFinalized: true, panelSize: 3, judgeScores: { seniorJudge: finalScore, judge1: finalScore, judge2: finalScore }, time: '1:30', ...extra,
  });
  let n = 0;
  const sheet = (comp, team, gender, ageGroup, type, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000${String(++n).padStart(2, '0')}`), competition: L.oid(comp), gender, ageGroup, competitionType: type, teamId: L.oid(tid(team)),
    playerScores, isLocked: true, lockedApparatus: [], ...at(DAY - n * 1000), ...extra,
  });
  s.scores = [
    // the older meet, Female Under12 Competition I: Pia's Pole (five seats, detailed slips), a Rope row not Final-Submitted
    sheet(COMP, 1, 'Female', 'Under12', 'Competition I', [
      row(KID, POLE, 8.95, { panelSize: 5, judgeSlips: five, deduction: 0.1, otherDeduction: '0.05' }),
      row(KID, ROPE, 9.9, { isFinalized: false }),
      // three seated, four slips: every slip counts
      row(pid(1), POLE, 8.2, { judgeSlips: [slip('SR_JUDGE', 8.2, 3, 1.2, 4), slip('J1', 8.1, 3, 1.1, 4), slip('J2', 8.3, 3.1, 1.2, 4), slip('J3', 7.5, 2.5, 1, 4)] }),
    ]),
    // Hawks in the same category: only Pole published by the Scorer; four seats with the Senior Judge
    sheet(COMP, 2, 'Female', 'Under12', 'Competition I', [
      row(pid(2), POLE, 9.1, { panelSize: 4, judgeSlips: [slip('SR_JUDGE', 9.1, 3.5, 1.5, 4.1), slip('J1', 9, 3.4, 1.5, 4.1), slip('J2', 9.2, 3.5, 1.5, 4.2), slip('J3', 8.9, 3.4, 1.4, 4.1)] }),
      row(pid(2), ROPE, 9.5),
    ], { isLocked: false, lockedApparatus: [POLE] }),
    // Competition II in the older meet: Pia again, still being scored (judge marks only: the board computes it)
    sheet(COMP, 1, 'Female', 'Under12', 'Competition II', [
      row(KID, POLE, 0, { averageMarks: 0, judgeScores: { seniorJudge: 8, judge1: 8.5, judge2: 8.25 } }),
    ]),
    // the newer meet: Pia on Pole and Rope (no slips), Hawks' athlete on Pole
    // two equal bests: the first stays the personal best; a row with no time
    sheet(COMP_A, 1, 'Female', 'Under12', 'Competition I', [row(KID, POLE, 9.3), row(KID, ROPE, 9.3, { time: undefined })]),
    sheet(COMP_A, 2, 'Female', 'Under12', 'Competition I', [row(pid(3), POLE, 9.3)]),
    // another coach's team in the category: in the standing, not in the coach's trend
    sheet(COMP, 4, 'Female', 'Under12', 'Competition I', [row(pid(5), POLE, 7.9)]),
    // the team's document is gone
    sheet(COMP_A, 9, 'Female', 'Under12', 'Competition II', [row(KID, POLE, 8)]),
    // a player with no name: theirs comes from the row
    sheet(COMP_A, 1, 'Male', 'Under16', 'Competition I', [{ ...row('64a0000000000000000000d3', POLE, 8.1), playerName: 'Row Name' }]),
    // not published
    sheet(COMP_A, 1, 'Female', 'Under14', 'Competition I', [row(KID, POLE, 9.99)], { isLocked: false }),
    // an inactive team of the coach's: not theirs any more
    sheet(COMP, 3, 'Male', 'Under14', 'Competition I', [row(pid(4), POLE, 7)]),
  ];
  s.players.push({ _id: L.oid('64a0000000000000000000d3'), loginId: 'nan.one.030310', emailType: 'none', password: L.hash('Player-Pass-3'), gender: 'Male', isActive: true, levelTeams: [], ...at(DAY) });
  return s;
}

const get = (name, actor, userType, p) => ({ name, actor, method: 'GET', path: p, ...(userType ? { userType } : {}) });

const STEPS = [
  { name: 'player: signs in', actor: 'kid', method: 'POST', path: L.P.player, body: { identifier: 'kid@x.test', password: 'Player-Pass-1' } },
  { name: 'second player: signs in', actor: 'pat', method: 'POST', path: L.P.player, body: { identifier: 'pat.two.020210', password: 'Player-Pass-2' } },
  { name: 'nameless player: signs in', actor: 'nan', method: 'POST', path: L.P.player, body: { identifier: 'nan.one.030310', password: 'Player-Pass-3' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach with no active team: signs in', actor: 'nora', method: 'POST', path: L.P.coach, body: { email: 'nora@x.io', password: 'Coach-Pass-2' } },
  get('player: their published performances', 'kid', 'player', '/api/stats/player'),
  get('player: none yet', 'pat', 'player', '/api/stats/player'),
  get('player: no name on the account', 'nan', 'player', '/api/stats/player'),
  get('coach: their athletes and team trend', 'coach', 'coach', '/api/stats/coach'),
  get('coach: no active team', 'nora', 'coach', '/api/stats/coach'),
  get('coach: refused on the player route', 'coach', 'coach', '/api/stats/player'),
  get('player: refused on the coach route', 'kid', 'player', '/api/stats/coach'),
  get('anonymous: refused', 'anon', null, '/api/stats/player'),
];

recordSteps({
  label: 'statsboard',
  script: 'statsboard.js',
  out: OUT,
  mongoPort: 27214,
  nodePort: 5187,
  db: 'twin_test_statsboard_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
