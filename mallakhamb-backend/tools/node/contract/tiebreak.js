#!/usr/bin/env node
'use strict';
/**
 * Tie-break draws oracle (Stage 4 wave 4d, results RS2): Node's real server in production (contract/login.js's
 * settings) recording and clearing a lucky draw (tie-break-draw.controller.js / .service.js, tie-break-draw.validator.js)
 * on the admin's and the Super Admin's routes: contract/tiebreak.json.
 *
 * A Competition I standing with a three-way tie on Pole that awaits a draw and a Rope tie already drawn; a
 * Competition II tie. A Competition I draw recomputes the meet's Competition III finals (the qualifications dump).
 *
 *   node contract/tiebreak.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'tiebreak.json');
const COMP = '64c000000000000000000009'; // the admin's meet
const C1 = '64a0000000000000000000c1';
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks')];
  const entry = (p, gender, ageGroup, apparatus) => ({ player: L.oid(pid(p)), gender, ageGroup, apparatus: { competition_1: apparatus } });
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2', 'competition_3'],
    apparatusConfig: { competition_1: [POLE, ROPE], competition_2: [POLE, ROPE], competition_3: [POLE, ROPE] },
    admins: [], ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under12' }], customAgeGroups: [], isDeleted: false, ...at(DAY),
    registeredTeams: [
      { team: L.oid(tid(1)), coach: L.oid(C1), isSubmitted: true, isActive: true, players: [entry(1, 'Male', 'Under14', [POLE, ROPE]), entry(2, 'Male', 'Under14', [POLE, ROPE]), entry(7, 'Female', 'Under12', [POLE])] },
      { team: L.oid(tid(2)), coach: L.oid(C1), isSubmitted: true, isActive: true, players: [entry(3, 'Male', 'Under14', [POLE]), entry(4, 'Male', 'Under14', [POLE]), entry(8, 'Female', 'Under12', [POLE])] },
    ],
  }];
  const same = { averageMarks: 9, judgeScores: { seniorJudge: 9, judge1: 9, judge2: 9, judge3: 9 }, panelSize: 3, time: '1:30', isFinalized: true };
  const row = (p, apparatus, finalScore, extra = {}) => ({ playerId: L.oid(pid(p)), playerName: `P${p}`, apparatus, ...same, finalScore, ...extra });
  const sheet = (n, gender, ageGroup, type, team, playerScores) => ({
    _id: L.oid(`64d0000000000000000000a${n}`), competition: L.oid(COMP), gender, ageGroup, competitionType: type, teamId: L.oid(tid(team)),
    playerScores, isLocked: true, lockedApparatus: [], ...at(DAY),
  });
  s.scores = [
    // Pole: P1, P2 and P3 level in every respect (a draw awaited); P4 behind. Rope: P1 and P2 level, already drawn.
    sheet(1, 'Male', 'Under14', 'Competition I', 1, [row(1, POLE, 9), row(2, POLE, 9), row(1, ROPE, 8.5), row(2, ROPE, 8.5)]),
    sheet(2, 'Male', 'Under14', 'Competition I', 2, [row(3, POLE, 9), row(4, POLE, 8)]),
    // Competition II: P7 and P8 level
    sheet(3, 'Female', 'Under12', 'Competition II', 1, [row(7, POLE, 8.75)]),
    sheet(4, 'Female', 'Under12', 'Competition II', 2, [row(8, POLE, 8.75)]),
  ];
  s.tiebreakdraws = [{
    _id: L.oid('64d0000000000000000000b1'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1', apparatus: ROPE,
    groupKey: `${pid(1)},${pid(2)}`, order: [L.oid(pid(2)), L.oid(pid(1))], tiedScore: 8.5, notes: '', recordedBy: null, recordedByName: '', recordedByRole: '', recordedAt: null, ...at(DAY),
  }];
  return s;
}

const UA = { 'User-Agent': 'twinrun-tiebreak/1', 'X-Forwarded-For': '203.0.113.7' };
const A = `/api/admin/tie-break/draws?competitionId=${COMP}`;
const S = '/api/superadmin/tie-break/draws';
const male = { gender: 'Male', ageGroup: 'Under14', competitionType: 'Competition I', apparatus: POLE };
const IDENTITY = ['competition', 'gender', 'ageGroup', 'competitionType', 'apparatus', 'groupKey'];
const ad = (name, method, body, p = A) => ({ name: `admin: ${name}`, actor: 'admin', method, path: p, userType: 'admin', sendHeaders: UA, settleData: IDENTITY, ...(body === undefined ? {} : { body }) });
const su = (name, method, body, p = S) => ({ name: `super admin: ${name}`, actor: 'super', method, path: p, userType: 'superadmin', sendHeaders: UA, settleData: IDENTITY, ...(body === undefined ? {} : { body }) });
const key = (...n) => n.map(pid).sort().join(',');

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // ---- record: the validator
  ad('record: nothing', 'POST', {}),
  ad('record: bad values', 'POST', { gender: 'X', ageGroup: 'Under99x', competitionType: 'competition_9', apparatus: 'Mat', order: 'p1', notes: 7 }),
  ad('record: one athlete, notes too long', 'POST', { ...male, order: [pid(1)], notes: 'n'.repeat(501) }),
  ad('record: a bad id in the order', 'POST', { ...male, order: [pid(1), 'nope', 12] }),
  ad('record: the standing in the query only', 'POST', { order: [pid(1), pid(2)] }, `${A}&gender=Male&ageGroup=Under14&competitionType=competition_1&apparatus=${encodeURIComponent(POLE)}`),
  // ---- record: the service
  ad('record: numbers pass the validator, not the standing', 'POST', { ...male, order: [5, 6] }),
  ad('record: an athlete twice', 'POST', { ...male, order: [pid(1), pid(1)] }),
  ad('record: athletes not tied', 'POST', { ...male, order: [pid(1), pid(4)] }),
  ad('record: two of a three-way tie', 'POST', { ...male, order: [pid(1), pid(2)] }),
  ad('record: the three-way tie (the finals recomputed)', 'POST', { ...male, order: [pid(3), pid(1), pid(2)], notes: '  drawn at the desk  ' }),
  ad('record: drawn again, another order (slug, apparatus key)', 'POST', { ...male, competitionType: 'competition_1', apparatus: 'Pole Mallakhamb', order: [pid(2), pid(3), pid(1)] }),
  { name: 'admin: the results show the draw', actor: 'admin', method: 'GET', path: `/api/admin/scores/individual?competitionId=${COMP}&gender=Male&ageGroup=Under14&competitionType=competition_1`, userType: 'admin' },
  // ---- clear
  ad('clear: no group', 'DELETE', { ...male }),
  ad('clear: one athlete', 'DELETE', { ...male, groupKey: pid(1) }),
  ad('clear: a bad id', 'DELETE', { ...male, groupKey: `${pid(1)},nope` }),
  ad('clear: a group with no draw', 'DELETE', { ...male, groupKey: key(1, 4) }),
  ad('clear: the Rope draw, ids in any order', 'DELETE', { ...male, apparatus: ROPE, groupKey: `${pid(2)},${pid(1)}` }),
  ad('clear: the Rope draw again', 'DELETE', { ...male, apparatus: ROPE, groupKey: key(1, 2) }),
  ad('clear: the Pole draw (the finals recomputed)', 'DELETE', { ...male, groupKey: key(3, 1, 2) }),
  // ---- the Super Admin
  su('record: no meet', 'POST', { gender: 'Female', ageGroup: 'Under12', competitionType: 'competition_2', apparatus: POLE, order: [pid(8), pid(7)] }),
  su('record: Competition II, the meet in the body', 'POST', { competitionId: COMP, gender: 'Female', ageGroup: 'Under12', competitionType: 'Competition II', apparatus: POLE, order: [pid(8), pid(7)] }),
  su('clear: Competition II, the meet as competition', 'DELETE', { competition: COMP, gender: 'Female', ageGroup: 'Under12', competitionType: 'competition_2', apparatus: POLE, groupKey: key(7, 8) }),
  su('clear: nothing', 'DELETE', {}),
  // ---- the guards
  { name: 'coach: refused', actor: 'coach', method: 'POST', path: A, userType: 'coach', body: { ...male, order: [pid(1), pid(2)] } },
  { name: 'admin: refused on the Super Admin route', actor: 'admin', method: 'DELETE', path: S, userType: 'admin', body: {} },
];

recordSteps({
  label: 'tiebreak',
  script: 'tiebreak.js',
  out: OUT,
  mongoPort: 27212,
  nodePort: 5185,
  db: 'twin_test_tiebreak_e2e',
  // an upsert's base document takes the filter's equality fields in an order mongod does not fix
  unorderedFields: {
    tiebreakdraws: IDENTITY,
    qualifications: ['competition', 'competitionType', 'gender', 'ageGroup', 'apparatus'],
  },
  collections: ['tiebreakdraws', 'qualifications'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 300 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
