#!/usr/bin/env node
'use strict';
/**
 * Public board oracle (Stage 4 wave 4d, results RS3): Node's real server in production (contract/login.js's settings)
 * answering the anonymous reads of public.controller.js: GET /api/public/competitions, /cop-rules (with its ETag and
 * 304), /teams and /team-championship: contract/publicboard.json.
 *
 *   node contract/publicboard.js [--check]
 */
const crypto = require('node:crypto');
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { requireServer } = require('../lib/server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'publicboard.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca'; // login.js's National Cup: no team size
const GONE = '64c0000000000000000000ee';
const C1 = '64a0000000000000000000c1';
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd${String(n).padStart(2, '0')}`;
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';

const COP = requireServer('src/config/cop-rules').getCopRulesData();
const ETAG = `W/"cop-${crypto.createHash('sha1').update(JSON.stringify(COP)).digest('hex').slice(0, 16)}"`;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name, extra = {}) => ({ _id: L.oid(tid(n)), name, description: `${name} club`, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(DAY), ...extra });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks', { isActive: false, description: undefined }), team(3, 'Draft'), team(4, 'Owls')]; // team 5's document is gone
  const kid = (n, first, gender) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Kid', email: `${first.toLowerCase()}@x.io`, emailType: 'self', gender, ageGroup: 'Under14',
    dateOfBirth: L.date(Date.parse('2013-05-06')), password: 'hash', registrationNumber: `R${n}`, stateUnit: 'Pune', isActive: true, levelTeams: [], ...at(DAY),
  });
  s.players = [...s.players, ...[1, 2, 3, 4, 5, 6, 7].map((n) => kid(n, `K${n}`, 'Male'))];
  const place = (p, ageGroup = 'Under14', gender = 'Male') => ({ player: L.oid(pid(p)), ageGroup, gender, apparatus: { competition_1: [POLE] } });
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing', description: 'not public', maxTeamSize: 4,
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'], admins: [], ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }],
    customAgeGroups: [], apparatusConfig: { competition_1: [POLE, ROPE] }, isDeleted: false, ...at(DAY),
    registeredTeams: [
      { team: L.oid(tid(1)), coach: L.oid(C1), isSubmitted: true, isActive: true, paymentStatus: 'completed', players: [place(1), place(2), place(3), place(4), { player: L.oid('64a00000000000000000ee01'), ageGroup: 'Under14', gender: 'Male' }] },
      { team: L.oid(tid(2)), coach: L.oid(C1), isSubmitted: true, players: [place(5), place(6)] },
      { team: L.oid(tid(3)), coach: L.oid(C1), isSubmitted: false, players: [place(7)] },
      { team: L.oid(tid(4)), coach: L.oid(C1), isSubmitted: true, isActive: false, players: [place(7)] },
      { team: L.oid(tid(5)), coach: L.oid(C1), isSubmitted: true, players: [place(7)] },
    ],
  }, {
    _id: L.oid('64c0000000000000000000c8'), name: 'Old Open', level: 'state', place: 'Nagpur', year: 2025, status: 'completed',
    startDate: L.date(L.NOW - 400 * DAY), endDate: L.date(L.NOW - 399 * DAY), ...at(400 * DAY),
  }];
  const row = (p, apparatus, finalScore, extra = {}) => ({ playerId: L.oid(pid(p)), playerName: `K${p}`, apparatus, finalScore, averageMarks: finalScore, isFinalized: true, ...extra });
  let n = 0;
  const sheet = (comp, team, gender, ageGroup, type, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000${String(++n).padStart(2, '0')}`), competition: L.oid(comp), gender, ageGroup, competitionType: type, teamId: L.oid(tid(team)),
    playerScores, isLocked: true, lockedApparatus: [], ...at(DAY - n * 1000), ...extra,
  });
  s.scores = [
    // Tigers: four on Pole (best 3 count), one on Rope, one row not Final-Submitted
    sheet(COMP, 1, 'Male', 'Under14', 'Competition I', [row(1, POLE, 9.1), row(2, POLE, 8.7), row(3, POLE, 8.05), row(4, POLE, 9.3), row(1, ROPE, 8.4), row(2, ROPE, 9.9, { isFinalized: false })]),
    // Hawks: only Pole published by the Scorer; a row with no score
    sheet(COMP, 2, 'Male', 'Under14', 'Competition I', [row(5, POLE, 9.4), row(6, POLE, undefined), row(7, POLE, null), row(5, ROPE, 9.8)], { isLocked: false, lockedApparatus: [POLE] }),
    // not published
    sheet(COMP, 3, 'Male', 'Under14', 'Competition I', [row(7, POLE, 9.9)], { isLocked: false }),
    // the team's document is gone
    sheet(COMP, 5, 'Male', 'Under14', 'Competition I', [row(7, POLE, 9.6)]),
    // Competition II: not the team championship
    sheet(COMP, 1, 'Male', 'Under14', 'Competition II', [row(1, POLE, 9.95)]),
    // another meet, no team size: one team of six counted as the default
    sheet(COMP_A, 1, 'Male', 'Under14', 'Competition I', [row(1, POLE, 9), row(2, POLE, 8), row(3, POLE, 7), row(4, POLE, 6.5), row(5, POLE, 6), row(6, POLE, 5.5)]),
  ];
  return s;
}

const get = (name, p, extra = {}) => ({ name, actor: 'anon', method: 'GET', path: `/api/public${p}`, ...extra });
const COP_HEADERS = { keepHeaders: ['etag', 'cache-control'] };

const STEPS = [
  get('competitions: every meet not deleted, newest first, the public fields', '/competitions'),
  get('cop-rules: the tables, cached, with an ETag', '/cop-rules', COP_HEADERS),
  get('cop-rules: the same ETag answers 304', '/cop-rules', { ...COP_HEADERS, sendHeaders: { 'If-None-Match': ETAG } }),
  get('cop-rules: another ETag gets the tables', '/cop-rules', { ...COP_HEADERS, sendHeaders: { 'If-None-Match': 'W/"cop-0"' } }),
  get('teams: no meet', '/teams'),
  get('teams: an empty meet id', '/teams?competitionId='),
  get('teams: a bad meet id', '/teams?competitionId=nope'),
  get('teams: a meet that does not exist', `/teams?competitionId=${GONE}`),
  get('teams: the submitted squads, players projected', `/teams?competitionId=%20${COMP}%20`),
  get('teams: a meet with none', `/teams?competitionId=${COMP_A}`),
  get('championship: nothing', '/team-championship'),
  get('championship: bad values', '/team-championship?competitionId=nope&gender=male&ageGroup=U14'),
  get('championship: best 3 of a team of 4', `/team-championship?competitionId=${COMP}&gender=Male&ageGroup=Under14`),
  get('championship: no team size (the default)', `/team-championship?competitionId=${COMP_A}&gender=Male&ageGroup=Under14`),
  get('championship: a category with none', `/team-championship?competitionId=${COMP}&gender=Female&ageGroup=Under14`),
  get('championship: a meet that does not exist', `/team-championship?competitionId=${GONE}&gender=Male&ageGroup=Under14`),
];

recordSteps({
  label: 'publicboard',
  script: 'publicboard.js',
  out: OUT,
  mongoPort: 27213,
  nodePort: 5186,
  db: 'twin_test_publicboard_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
