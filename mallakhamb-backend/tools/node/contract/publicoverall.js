#!/usr/bin/env node
'use strict';
/**
 * Overall Team Championship oracle (sync decb4c0): Node's real server in production (contract/login.js's settings)
 * answering the anonymous GET /api/public/overall-team-championship: one gender across every age group x apparatus
 * the meet runs, complete teams first, totals on two decimals, `provisional` while an entry has no published row:
 * contract/publicoverall.json.
 *
 *   node contract/publicoverall.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'publicoverall.json');
const M1 = '64c0000000000000000000d1'; // everything published
const M2 = '64c0000000000000000000d2'; // an entry with nothing published, per-gender apparatus, the default team size
const M3 = '64c0000000000000000000d3'; // no age groups
const M4 = '64c0000000000000000000d4'; // deleted, with scores
const GONE = '64c0000000000000000000ee';
const C1 = '64a0000000000000000000c1';
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd${String(n).padStart(2, '0')}`;
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, description: `${name} club`, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(3, 'Lions'), team(4, 'Owls'), team(5, 'Draft')];
  const kid = (n, gender) => ({
    _id: L.oid(pid(n)), firstName: `K${n}`, lastName: 'Kid', email: `k${n}@x.io`, emailType: 'self', gender, ageGroup: 'Under14',
    dateOfBirth: L.date(Date.parse('2013-05-06')), password: 'hash', registrationNumber: `R${n}`, stateUnit: 'Pune', isActive: true, levelTeams: [], ...at(DAY),
  });
  s.players = [...s.players, ...Array.from({ length: 40 }, (_, i) => kid(i + 1, i % 2 ? 'Female' : 'Male'))];
  const place = (p, ageGroup, gender = 'Male', apparatus) => ({ player: L.oid(pid(p)), ageGroup, gender, ...(apparatus ? { apparatus: { competition_1: apparatus } } : {}) });
  const meet = (id, name, extra = {}) => ({
    _id: L.oid(id), name, level: 'district', place: 'Pune', year: 2026, status: 'ongoing', startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY),
    competitionTypes: ['competition_1'], admins: [], customAgeGroups: [], isDeleted: false, ...at(DAY), ...extra,
  });
  const ages = [{ gender: 'Male', ageGroup: 'Under14' }, { gender: 'Male', ageGroup: 'Under12' }, { gender: 'Female', ageGroup: 'Under14' }];
  const reg = (n, players, extra = {}) => ({ team: L.oid(tid(n)), coach: L.oid(C1), isSubmitted: true, isActive: true, players, ...extra });
  s.competitions = [
    ...s.competitions,
    meet(M1, 'Overall Meet', {
      maxTeamSize: 4, ageGroups: ages, apparatusConfig: { competition_1: [POLE, ROPE] },
      registeredTeams: [
        reg(1, [1, 3, 5].map((p) => place(p, 'Under12')).concat([7, 9, 11].map((p) => place(p, 'Under14')))),
        reg(2, [13, 15, 17].map((p) => place(p, 'Under12')).concat([19, 21, 23].map((p) => place(p, 'Under14')))),
        reg(3, [25, 27, 29].map((p) => place(p, 'Under12'))),
        reg(4, [31, 33, 35].map((p) => place(p, 'Under12')).concat([37, 39, 1].map((p) => place(p, 'Under14')))),
        reg(5, [5], { isSubmitted: false }),
      ],
    }),
    meet(M2, 'Provisional Meet', {
      ageGroups: ages, apparatusByGender: { competition_1: { Male: [POLE], Female: [POLE, ROPE] } }, apparatusConfig: { competition_1: [POLE, ROPE] },
      registeredTeams: [reg(1, [place(1, 'Under12', 'Male'), place(3, 'Under14', 'Male', [ROPE]), place(2, 'Under14', 'Female')])],
    }),
    meet(M4, 'Deleted Meet', { isDeleted: true, ageGroups: ages, apparatusConfig: { competition_1: [POLE] }, registeredTeams: [reg(1, [place(1, 'Under12', 'Male')])] }),
    meet(M3, 'Empty Meet', { ageGroups: [], apparatusConfig: { competition_1: [POLE] }, registeredTeams: [reg(1, [place(1, 'Under12')])] }),
  ];
  const row = (p, apparatus, finalScore, extra = {}) => ({ playerId: L.oid(pid(p)), playerName: `K${p}`, apparatus, finalScore, averageMarks: finalScore, isFinalized: true, ...extra });
  let n = 0;
  const sheet = (comp, t, gender, ageGroup, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000${String(++n).padStart(2, '0')}`), competition: L.oid(comp), gender, ageGroup, competitionType: 'Competition I', teamId: L.oid(tid(t)),
    playerScores, isLocked: true, lockedApparatus: [], ...at(DAY - n * 1000), ...extra,
  });
  const both = (ps, a, b) => [row(ps, POLE, a), row(ps, ROPE, b)];
  s.scores = [
    // Tigers: complete (three of three on both apparatus in both age groups); a fourth athlete's lower score is dropped
    sheet(M1, 1, 'Male', 'Under12', [...both(1, 9.125, 8.5), ...both(3, 8.875, 9.2), ...both(5, 9, 8.25), row(5, POLE, 5)]),
    sheet(M1, 1, 'Male', 'Under14', [...both(7, 9.3, 9.1), ...both(9, 8.7, 8.8), ...both(11, 9.05, 8.45)]),
    // Hawks: complete, the same total as Owls (a shared placing)
    sheet(M1, 2, 'Male', 'Under12', [...both(13, 8, 8), ...both(15, 8, 8), ...both(17, 8, 8)]),
    sheet(M1, 2, 'Male', 'Under14', [...both(19, 8, 8), ...both(21, 8, 8), ...both(23, 8, 8)]),
    // Lions: only one age group (a gap), a high total
    sheet(M1, 3, 'Male', 'Under12', [...both(25, 9.9, 9.9), ...both(27, 9.9, 9.9), ...both(29, 9.9, 9.9)]),
    // Owls: complete, level with Hawks; one athlete absent in Under14 but a fourth fills in
    sheet(M1, 4, 'Male', 'Under12', [...both(31, 8, 8), ...both(33, 8, 8), ...both(35, 8, 8)]),
    sheet(M1, 4, 'Male', 'Under14', [...both(37, 8, 8), ...both(39, 8, 8), ...both(1, 8, 8), row(2, POLE, 9.9, { isAbsent: true }), row(4, POLE, 9.8, { isFinalized: false })]),
    // a row not Final-Submitted, a Competition II sheet, a sheet that is not published
    sheet(M1, 3, 'Male', 'Under14', [row(25, POLE, 9.9, { isFinalized: false })], { isLocked: false }),
    { ...sheet(M1, 1, 'Male', 'Under12', [row(1, POLE, 9.99)]), competitionType: 'Competition II' },
    // the Female standing: no entries on it
    sheet(M1, 1, 'Female', 'Under14', [...both(2, 9, 9)]),
    // Provisional Meet: two published rows, the third entry has none
    sheet(M2, 1, 'Male', 'Under12', [row(1, POLE, 9)]),
    sheet(M2, 1, 'Male', 'Under14', [row(3, POLE, 9)]),
    sheet(M3, 1, 'Male', 'Under12', [row(1, POLE, 9)]),
    sheet(M4, 1, 'Male', 'Under12', [row(1, POLE, 9)]),
  ];
  return s;
}

const get = (name, p) => ({ name, actor: 'anon', method: 'GET', path: `/api/public/overall-team-championship${p}` });

const STEPS = [
  get('nothing', ''),
  get('bad values', '?competitionId=nope&gender=male'),
  get('no gender', `?competitionId=${M1}`),
  get('a gender that is not one', `?competitionId=${M1}&gender=Other`),
  get('Male: complete teams first, shared placing', `?competitionId=${M1}&gender=Male`),
  get('Female: one entry short everywhere', `?competitionId=${M1}&gender=Female`),
  get('Male: an entry with nothing published (provisional)', `?competitionId=${M2}&gender=Male`),
  get('Female: per-gender apparatus', `?competitionId=${M2}&gender=Female`),
  get('a meet with no age groups', `?competitionId=${M3}&gender=Male`),
  get('a deleted meet', `?competitionId=${M4}&gender=Male`),
  get('a meet that does not exist', `?competitionId=${GONE}&gender=Male`),
  get('a space around the id', `?competitionId=%20${M1}%20&gender=Male`),
];

recordSteps({
  label: 'publicoverall',
  script: 'publicoverall.js',
  out: OUT,
  mongoPort: 27220,
  nodePort: 5193,
  db: 'twin_test_publicoverall_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
