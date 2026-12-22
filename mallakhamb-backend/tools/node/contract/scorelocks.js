#!/usr/bin/env node
'use strict';
/**
 * Score locks oracle (Stage 4 wave 4c, scoring SC2): Node's real server in production (contract/login.js's settings)
 * answering the sheet unlock, the athlete unlock ("Unlock for judges"), the Edit My Score restore (admin, Super Admin,
 * Senior Judge) and the category lock: contract/scorelocks.json.
 *
 * The meet runs legacy finals, so a Competition I change recomputes nothing (qualification is wave 4d); a Competition
 * II or III change still freezes its finals (`markStarted`), which the qualifications dump shows.
 *
 *   node contract/scorelocks.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps, watcher } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'scorelocks.json');
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const COMP_A = '64c0000000000000000000ca'; // the judge's meet in login.js
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const sid = (n) => `64d0000000000000000000a${n}`;
const MISSING = '64d00000000000000000ffff';
const C1 = '64a0000000000000000000c1';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(3, 'Lions')];
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing', legacyFinals: true,
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2', 'competition_3'],
    admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, registeredTeams: [], ...at(DAY),
  }];
  let rowN = 0;
  const oid = (prefix) => L.oid(`${prefix}${String(++rowN).padStart(4, '0')}`);
  const slip = (judgeRole, editCount) => ({ _id: oid('64d00000000000000000'), judgeRole, editCount, total: 8 });
  const ps = (p, apparatus, extra = {}) => ({ _id: oid('64d00000000000000001'), playerId: L.oid(pid(p)), playerName: `P${p}`, apparatus, ...extra });
  const score = (n, comp, gender, ageGroup, type, team, playerScores, extra = {}) => ({
    _id: L.oid(sid(n)), competition: L.oid(comp), gender, ageGroup, competitionType: type, teamId: L.oid(tid(team)), playerScores, isLocked: false, ...at(DAY), ...extra,
  });
  const done = { isFinalized: true, finalizedAt: L.date(L.NOW - DAY), finalScore: 9, averageMarks: 9 };
  s.scores = [
    // the sheet unlock: P1 reopens, the absent P2 stays final
    score(1, COMP, 'Male', 'Under14', 'Competition I', 1, [
      ps(1, 'Pole Mallakhamb', { ...done, judgeSlips: [slip('SR_JUDGE', 3)] }),
      ps(2, 'Pole Mallakhamb', { ...done, isAbsent: true, finalScore: 0, time: '1:00' }),
    ], { isLocked: true, lockedApparatus: ['Pole Mallakhamb'], lockedBy: L.oid('64a0000000000000000000a1'), lockedAt: L.date(L.NOW - DAY) }),
    // the athlete unlock
    score(2, COMP, 'Male', 'Under14', 'Competition I', 2, [
      ps(4, 'Pole Mallakhamb', { ...done, isAbsent: true, finalScore: 0, time: '0:45' }),
      ps(3, 'Pole Mallakhamb', done),
      ps(3, 'Rope Mallakhamb', done),
    ], { isLocked: true, lockedApparatus: ['Pole Mallakhamb', 'Rope Mallakhamb'] }),
    // Competition II and III: their finals freeze
    score(3, COMP, 'Male', 'Under14', 'Competition II', 1, [ps(1, 'Pole Mallakhamb', done), ps(1, 'Rope Mallakhamb', done)], { isLocked: true }),
    score(4, COMP, 'Male', 'Under14', 'Competition III', 2, [ps(3, 'Pole Mallakhamb', done), ps(4, 'Rope Mallakhamb', done)], { isLocked: true, lockedApparatus: ['Pole Mallakhamb'] }),
    // another meet's sheet (no rows' defaults stored: a save writes them)
    score(5, COMP_A, 'Male', 'Under14', 'Competition I', 1, [{ _id: oid('64d00000000000000001'), playerId: L.oid(pid(1)), playerName: 'P1' }], { isLocked: true }),
    // the Edit My Score restores
    score(6, COMP, 'Male', 'Under14', 'Competition I', 3, [
      ps(5, 'Pole Mallakhamb', { judgeSlips: [slip('SR_JUDGE', 3), slip('J1', 3), slip('J2', 1), slip('CHIEF', 2)] }),
      ps(5, 'Rope Mallakhamb', { judgeSlips: [slip('SR_JUDGE', 3)] }),
      ps(6, 'Pole Mallakhamb', { ...done, judgeSlips: [slip('J1', 3)] }),
    ]),
    score(7, COMP, 'Female', 'Under14', 'Competition I', 3, [ps(7, 'Pole Mallakhamb', { judgeSlips: [slip('J1', 3), slip('J2', '2'), slip('J3', 0)] })]),
  ];
  const q = (n, type, ageGroup, apparatus, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000c${n}`), competition: L.oid(COMP), competitionType: type, gender: 'Male', ageGroup, apparatus, status: 'waiting',
    qualifiers: [], tied: [], skipped: [], slices: [], waitingFor: [], withdrawn: [], drawOrders: [], computedAt: null, finalizedAt: null, finalizedBy: null,
    frozenAt: null, staleSince: null, staleNote: '', ...at(DAY), ...extra,
  });
  s.qualifications = [
    q(1, 'competition_2', 'Under14', null),
    q(2, 'competition_2', 'Under16', null),
    q(3, 'competition_3', 'Under14', 'Pole Mallakhamb'),
    // already started: stays as it was
    q(4, 'competition_3', 'Under14', 'Rope Mallakhamb', { frozenAt: L.date(L.NOW - DAY) }),
    // not scored on this sheet: stays open
    q(5, 'competition_3', 'Under14', 'Hanging Mallakhamb'),
  ];
  const seat = (n, judgeType, apparatus) => ({
    _id: L.oid(`64e00000000000000000ac0${n}`), judgeAccount: L.oid('64a0000000000000000000b1'), competition: L.oid(COMP), competitionTypes: ['competition_1'],
    gender: 'Male', ageGroup: 'Under14', apparatus, judgeNo: n, judgeType, isActive: true, ...at(DAY),
  });
  s.judgeassignments.push(seat(1, 'Senior Judge', 'Pole Mallakhamb'), seat(2, 'Judge 1', 'Rope Mallakhamb'));
  return s;
}

// the audit row records the address and agent: both fixed, as Java's harness sends them
const UA = { 'User-Agent': 'twinrun-scores/1', 'X-Forwarded-For': '203.0.113.7' };
const put = (actor, userType) => (name, p, body) => ({ name, actor, method: 'PUT', path: p, userType, sendHeaders: UA, ...(body === undefined ? {} : { body }) });
const ad = put('admin', 'admin');
const sa = put('super', 'superadmin');
const jd = put('judge', 'judge');
const q = `?competitionId=${COMP}`;
const A = '/api/admin/scores';
const S = '/api/superadmin/scores';
const J = '/api/judge/scores';

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  // a super admin's socket that watches the broadcasts, and the admin's in no room (Stage 5)
  { name: 'admin: a socket in no room', socket: 'connect', as: 'idle', actor: 'admin', auth: { token: '<token>' } },
  ...watcher('super', 'watch', [['Male', 'Under14', 'competition_1'], ['Male', 'Under14', 'competition_2'], ['Male', 'Under14', 'competition_3'], ['Female', 'Under14', 'competition_1']], [COMP, COMP_A]),
  { name: 'judge: signs in', actor: 'judge', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  // ---- the sheet unlock
  ad('unlock: a score id that is not an id', `${A}/nope/unlock${q}`),
  ad('unlock: no such sheet', `${A}/${MISSING}/unlock${q}`),
  ad('unlock: another meet\'s sheet', `${A}/${sid(5)}/unlock${q}`),
  ad('unlock: the sheet, every athlete but the absent one reopened', `${A}/${sid(1)}/unlock${q}`, { note: 'x' }),
  sa('unlock: Super Admin, another meet', `${S}/${sid(5)}/unlock`),
  sa('unlock: Super Admin, Competition II freezes its final', `${S}/${sid(3)}/unlock`),
  sa('unlock: Super Admin, a score id that is not an id', `${S}/nope/unlock`),
  // ---- the athlete unlock
  ad('athlete: ids that are not ids', `${A}/nope/players/${pid(3)}/unlock${q}`, {}),
  ad('athlete: not on the sheet', `${A}/${sid(2)}/players/${pid(7)}/unlock${q}`, {}),
  ad('athlete: not on that apparatus', `${A}/${sid(2)}/players/${pid(4)}/unlock${q}`, { apparatus: 'Rope Mallakhamb' }),
  ad('athlete: another meet\'s sheet', `${A}/${sid(5)}/players/${pid(1)}/unlock${q}`, {}),
  ad('athlete: one apparatus reopened', `${A}/${sid(2)}/players/${pid(3)}/unlock${q}`, { apparatus: 'Rope Mallakhamb' }),
  ad('athlete: an absent athlete un-marked (apparatus not a string: the first row)', `${A}/${sid(2)}/players/${pid(4)}/unlock${q}`, { apparatus: 7 }),
  sa('athlete: Super Admin, Competition III freezes the apparatus scored', `${S}/${sid(4)}/players/${pid(3)}/unlock`, { apparatus: '' }),
  // ---- the Senior Judge's restore
  jd('senior: another meet in the token', `${J}/${sid(6)}/players/${pid(5)}/restore-edits`, { apparatus: 'Pole Mallakhamb', judgeType: 'Judge 1' }),
  { name: 'judge: switches to the meet', actor: 'judge', method: 'PUT', path: `/api/judge/competition/${COMP}/set`, userType: 'judge' },
  jd('senior: no seat named', `${J}/${sid(6)}/players/${pid(5)}/restore-edits`, { apparatus: 'Pole Mallakhamb' }),
  jd('senior: ids that are not ids', `${J}/${sid(6)}/players/nope/restore-edits`, { judgeType: 'Judge 1' }),
  jd('senior: no such sheet', `${J}/${MISSING}/players/${pid(5)}/restore-edits`, { judgeType: 'Judge 1' }),
  jd('senior: not the Senior Judge on this apparatus', `${J}/${sid(6)}/players/${pid(5)}/restore-edits`, { apparatus: 'Rope Mallakhamb', judgeType: 'Senior Judge' }),
  jd('senior: not seated on this category', `${J}/${sid(7)}/players/${pid(7)}/restore-edits`, { judgeType: 'Judge 1' }),
  jd('senior: a seat that is not a panel judge', `${J}/${sid(6)}/players/${pid(5)}/restore-edits`, { apparatus: 'Pole Mallakhamb', judgeType: 'Scorer' }),
  jd('senior: a Competition II sheet (the seat is Competition I)', `${J}/${sid(3)}/players/${pid(1)}/restore-edits`, { apparatus: 'Pole Mallakhamb', judgeType: 'Judge 1' }),
  jd('senior: the seat still has edits left', `${J}/${sid(6)}/players/${pid(5)}/restore-edits`, { apparatus: 'Pole Mallakhamb', judgeType: 'Judge 2' }),
  jd('senior: the athlete is final', `${J}/${sid(6)}/players/${pid(6)}/restore-edits`, { judgeType: 'Judge 1' }),
  jd('senior: one seat restored', `${J}/${sid(6)}/players/${pid(5)}/restore-edits`, { apparatus: 'Pole Mallakhamb', judgeType: 'Judge 1' }),
  // ---- the admin's and Super Admin's restore
  ad('restore: an unknown seat', `${A}/${sid(6)}/players/${pid(5)}/restore-edits${q}`, { judgeType: 'Scorer' }),
  ad('restore: the Senior Judge seat (with CHIEF)', `${A}/${sid(6)}/players/${pid(5)}/restore-edits${q}`, { apparatus: 'Pole Mallakhamb', judgeType: 'Senior Judge' }),
  ad('restore: every seat', `${A}/${sid(7)}/players/${pid(7)}/restore-edits${q}`, {}),
  ad('restore: another meet\'s sheet', `${A}/${sid(5)}/players/${pid(1)}/restore-edits${q}`, {}),
  sa('restore: Super Admin, a row with no slips (its defaults saved)', `${S}/${sid(5)}/players/${pid(1)}/restore-edits`, { judgeType: 'Judge 4' }),
  // ---- the category lock
  ad('lock: no age group', `${A}/lock${q}`, {}),
  ad('lock: a bad age group', `${A}/lock${q}`, { ageGroup: 'Under99x' }),
  ad('lock: every sheet of the age group in the meet', `${A}/lock${q}`, { ageGroup: ' Under14 ' }),
  sa('lock: Super Admin (no meet in the request)', `${S}/${sid(7)}/lock`, { ageGroup: 'Under14' }),
  // ---- the guards
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach: refused', actor: 'coach', method: 'PUT', path: `${A}/${sid(1)}/unlock${q}`, userType: 'coach' },
  jd('judge: refused on the admin route', `${A}/${sid(1)}/unlock${q}`),
];

recordSteps({
  label: 'scorelocks',
  script: 'scorelocks.js',
  out: OUT,
  mongoPort: 27202,
  nodePort: 5175,
  db: 'twin_test_scorelocks_e2e',
  collections: ['scores', 'qualifications', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
