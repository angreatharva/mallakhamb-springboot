#!/usr/bin/env node
'use strict';
/**
 * Score save oracle (Stage 4 wave 4c, scoring SC4): Node's real server in production (contract/login.js's settings)
 * answering admin.controller.js saveScores on the admin's, the Super Admin's, the judges' and the public route:
 * contract/scoresave.json.
 *
 * An admin's whole sheet and the merge onto a stored one, a slip an admin records for a seat, Final Submit, absent,
 * Lock & Submit and the apparatus lock; a panel judge's own slip and its edit count, the refusals, the Senior Judge's
 * Final Submit, the Scorer's time-only save and its lock gate. The meet runs legacy finals (a Competition I save
 * recomputes nothing); a Competition II save freezes its final, shown in the qualifications dump.
 *
 *   node contract/scoresave.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'scoresave.json');
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const C1 = '64a0000000000000000000c1';
const JO = '64a0000000000000000000b1';
const NIA = '64a0000000000000000000b2';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(3, 'Lions'), team(4, 'Bears')];
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing', legacyFinals: true,
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'],
    admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, registeredTeams: [], ...at(DAY),
  }];
  const seat = (n, account, judgeType, apparatus, judgeNo) => ({
    _id: L.oid(`64e00000000000000000ac0${n}`), judgeAccount: L.oid(account), competition: L.oid(COMP), competitionTypes: ['competition_1'],
    gender: 'Male', ageGroup: 'Under14', apparatus, judgeNo, judgeType, isActive: true, ...at(DAY),
  });
  // Nia's only seats are here, so her token names this meet; Jo switches to it
  s.judgeassignments.push(
    seat(1, JO, 'Senior Judge', 'Pole Mallakhamb', 1),
    seat(2, NIA, 'Judge 1', 'Pole Mallakhamb', 2),
    seat(3, '64a0000000000000000000b4', 'Judge 2', 'Pole Mallakhamb', 3),
    seat(4, '64a0000000000000000000b5', 'Judge 3', 'Pole Mallakhamb', 4),
    seat(5, JO, 'Scorer', 'Rope Mallakhamb', 0),
  );
  // a sheet whose Judge 1 slip has used every edit
  s.scores = [{
    _id: L.oid('64d0000000000000000000a9'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', competitionType: 'Competition I', teamId: L.oid(tid(4)),
    playerScores: [{ _id: L.oid('64d000000000000000010001'), playerId: L.oid(pid(6)), playerName: 'P6', apparatus: 'Pole Mallakhamb', judgeScores: { judge1: 7 },
      judgeSlips: [{ _id: L.oid('64d000000000000000000001'), judgeRole: 'J1', total: 7, editCount: 3 }] }],
    isLocked: false, lockedApparatus: [], ...at(DAY),
  }, {
    _id: L.oid('64d0000000000000000000aa'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', competitionType: 'Competition III', teamId: L.oid(tid(4)),
    playerScores: [], isLocked: true, lockedApparatus: [], ...at(DAY),
  }];
  s.qualifications = [{
    _id: L.oid('64d0000000000000000000c1'), competition: L.oid(COMP), competitionType: 'competition_2', gender: 'Male', ageGroup: 'Under14', apparatus: null, status: 'waiting',
    qualifiers: [], tied: [], skipped: [], slices: [], waitingFor: [], withdrawn: [], drawOrders: [], computedAt: null, finalizedAt: null, finalizedBy: null,
    frozenAt: null, staleSince: null, staleNote: '', ...at(DAY),
  }];
  return s;
}

const UA = { 'User-Agent': 'twinrun-scores/1', 'X-Forwarded-For': '203.0.113.7' };
const post = (actor, userType, p) => (name, body) => ({ name, actor, method: 'POST', path: p, userType, sendHeaders: UA, body });
const ad = post('admin', 'admin', `/api/admin/scores/save?competitionId=${COMP}`);
const sa = post('super', 'superadmin', '/api/superadmin/scores/save');
const nia = post('nia', 'judge', '/api/judge/scores/save');
const jo = post('judge', 'judge', '/api/judge/scores/save');
const pub = post('nia', 'judge', '/api/public/save-score');

const cat = (team, extra = {}) => ({ teamId: tid(team), gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1', ...extra });
const row = (p, extra = {}) => ({ playerId: pid(p), playerName: `P${p}`, apparatus: 'Pole Mallakhamb', ...extra });
const marks = { seniorJudge: 8, judge1: 7, judge2: 7.5, judge3: 8 };
const slip = (p, score, breakdown, extra = {}) => ({ ...cat(3), playerId: pid(p), playerName: `P${p}`, apparatus: 'Pole Mallakhamb', score, breakdown, ...extra });
const okSlip = { difficulty: { total: 2 }, combination: { total: 1.6 }, execution: 3, bonus: 0 };

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'judge 1: signs in', actor: 'nia', method: 'POST', path: L.P.judge, body: { email: 'nopanel@x.test', password: 'Judge-Pass-2' } },
  { name: 'senior judge: signs in', actor: 'judge', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  { name: 'senior judge: switches to the meet', actor: 'judge', method: 'PUT', path: `/api/judge/competition/${COMP}/set`, userType: 'judge' },
  // ---- sockets that watch the saves (Stage 5): the admin in both forms of the scoring room, judge 1 by its seats
  { name: 'admin: a socket', socket: 'connect', as: 'adm', actor: 'admin', auth: { token: '<token>' } },
  { name: 'admin: joins the scoring room', socket: 'emit', as: 'adm', event: 'join_scoring_room', data: { roomId: 'scoring_Male_Under14_competition_1' } },
  { name: 'admin: joins its other form', socket: 'emit', as: 'adm', event: 'join_scoring_room', data: { roomId: 'scoring_Male_Under14_Competition I' } },
  { name: 'admin: joins the Competition II room', socket: 'emit', as: 'adm', event: 'join_scoring_room', data: { roomId: 'scoring_Male_Under14_competition_2' } },
  { name: 'judge 1: a socket (joins its seats)', socket: 'connect', as: 'nia', actor: 'nia', auth: { token: '<token>' } },
  // ---- the admin's sheet
  ad('admin: missing fields', {}),
  ad('admin: a whole sheet, first save', { ...cat(1), playerScores: [row(1, { judgeScores: marks, time: '1:30', deduction: 0, otherDeduction: 0, judgeSlips: [{ judgeRole: 'SR_JUDGE', total: 8, executionScore: 3 }] })],
    judgeDetails: { desk: 'D1', email: 'desk@x.io', phone: '9', seniorJudge: { name: 'Jo', email: 'jo@x.io', phone: '1' } }, timeKeeper: 'Tim', scorer: 'Sue' }),
  ad('admin: the sheet again, merged (a mark added, a second athlete)', { ...cat(1), playerScores: [row(1, { judgeScores: { judge4: 7.25 }, judgeSlips: [{ judgeRole: 'J4', total: 7.25 }] }), row(2, { judgeScores: marks })] }),
  ad('admin: two marks and a breakdown, no slip (the breakdown is no one judge\'s)', { ...cat(1), playerScores: [row(8, { judgeScores: { seniorJudge: 8, judge1: 7 }, breakdown: okSlip })] }),
  ad('admin: a slip recorded for Judge 2', { ...cat(1), playerId: pid(1), playerName: 'P1', apparatus: 'Pole Mallakhamb', score: 7.8, judgeType: 'Judge 2', breakdown: { difficulty: { total: 2 }, combination: { total: 1.6 }, execution: 4, bonus: 0.2 } }),
  ad('admin: a slip over the ceiling', { ...cat(1), playerId: pid(1), score: 9, judgeType: 'Judge 2', breakdown: { difficulty: { total: 4 }, execution: 1 } }),
  ad('admin: a slip under the Execution floor', { ...cat(1), playerId: pid(1), score: 5, judgeType: 'Judge 2', breakdown: { execution: 0.05 } }),
  ad('admin: a slip for a seat that does not judge', { ...cat(1), playerId: pid(1), score: 5, judgeType: 'Scorer', breakdown: okSlip }),
  ad('admin: Final Submit', { ...cat(1), isFinalSubmit: true, panelSize: 5, playerScores: [row(2, { judgeScores: { ...marks, judge4: 7 } })] }),
  ad('admin: absent with no athlete', { ...cat(2), markAbsent: true }),
  ad('admin: an athlete marked absent', { ...cat(2), markAbsent: true, playerId: pid(3), playerName: 'P3', apparatus: 'Pole Mallakhamb', score: 9, playerScores: [row(9)] }),
  ad('admin: Lock & Submit', { ...cat(1), isLocked: true, timeKeeper: '', playerScores: [row(1, { judgeScores: marks })] }),
  ad('admin: a write to a locked apparatus', { ...cat(1), playerScores: [row(1, { judgeScores: marks })] }),
  ad('admin: a first save that locks (one apparatus, not the sheet)', { ...cat(2, { competitionType: 'competition_2' }), isLocked: true, playerScores: [row(2, { judgeScores: marks })] }),
  ad('admin: a sheet the admin locked', { ...cat(4, { competitionType: 'competition_3' }), playerScores: [row(1, { judgeScores: marks })] }),
  ad('admin: Competition II is its own sheet (no meet in the body)', { ...cat(1, { competitionType: 'competition_2' }), playerScores: [row(1, { judgeScores: marks })] }),
  ad('admin: Competition II with the meet in the body', { ...cat(1, { competitionType: 'Competition II' }), competition: COMP, playerScores: [row(1, { judgeScores: { judge1: 8 } })] }),
  // ---- the Super Admin
  sa('super admin: no meet anywhere', { ...cat(3), playerScores: [row(5)] }),
  sa('super admin: the meet in the body', { ...cat(3), competitionId: COMP, playerScores: [row(5, { apparatus: 'Rope Mallakhamb', judgeScores: { judge1: 6 }, time: '1:00' })] }),
  // ---- the panel
  nia('judge 1: the first slip (the panel size from the seats)', slip(4, 8, okSlip)),
  nia('judge 1: the slip again (an edit counted)', slip(4, 8.1, { ...okSlip, execution: 3.1 })),
  nia('judge 1: naming another seat as a Senior override', slip(4, 8, okSlip, { overrideBySenior: true, judgeType: 'Judge 2' })),
  nia('judge 1: Final Submit refused', { ...cat(3), isFinalSubmit: true, playerScores: [row(4, { judgeScores: marks })] }),
  nia('judge 1: absent refused', { ...cat(3), markAbsent: true, playerId: pid(4) }),
  nia('judge 1: no seat in that category', slip(4, 8, okSlip, { ageGroup: 'Under12' })),
  jo('senior judge: Final Submit', { ...cat(3), apparatus: 'Pole Mallakhamb', isFinalSubmit: true, playerScores: [row(4, { judgeScores: { seniorJudge: 8.5, judge1: 8.1, judge2: 8, judge3: 7.9 } })] }),
  nia('judge 1: refused once final', slip(4, 8.2, okSlip)),
  jo('scorer: the time and Other Deduction only', { ...cat(3), apparatus: 'Rope Mallakhamb', timeKeeper: 'Tia', playerScores: [row(5, { apparatus: 'Rope Mallakhamb', time: '2:10', otherDeduction: 0.123, judgeScores: { seniorJudge: 10 }, deduction: 5 }), row(6, { apparatus: 'Rope Mallakhamb', time: '1:20', otherDeduction: -1 })] }),
  jo('scorer: Lock & Submit waits for the Senior Judge', { ...cat(3), apparatus: 'Rope Mallakhamb', isLocked: true, playerScores: [row(5, { apparatus: 'Rope Mallakhamb', time: '2:10' })] }),
  ad('admin: marks after the Scorer\'s time (the final recomputed)', { ...cat(3), playerScores: [row(5, { apparatus: 'Rope Mallakhamb', judgeScores: marks })] }),
  jo('scorer: marks an athlete absent', { ...cat(3), apparatus: 'Rope Mallakhamb', markAbsent: true, playerId: pid(6), playerName: 'P6' }),
  nia('judge 1: every edit used', { ...slip(6, 7.5, okSlip), teamId: tid(4) }),
  pub('judge 1: a slip on the public route', { ...slip(7, 7.4, okSlip), teamId: tid(4) }),
  // ---- the guards
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach: refused on the admin route', actor: 'coach', method: 'POST', path: `/api/admin/scores/save?competitionId=${COMP}`, userType: 'coach', body: cat(1) },
  { name: 'coach: refused on the public route', actor: 'coach', method: 'POST', path: '/api/public/save-score', userType: 'coach', body: cat(1) },
];

recordSteps({
  label: 'scoresave',
  script: 'scoresave.js',
  out: OUT,
  mongoPort: 27204,
  nodePort: 5177,
  db: 'twin_test_scoresave_e2e',
  collections: ['scores', 'qualifications'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
