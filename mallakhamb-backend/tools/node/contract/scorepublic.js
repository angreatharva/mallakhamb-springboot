#!/usr/bin/env node
'use strict';
/**
 * Public scores oracle (Stage 4 wave 4c, scoring SC6): Node's real server in production (contract/login.js's
 * settings) answering GET /api/public/scores (public.service.js getPublicScores): contract/scorepublic.json.
 *
 * Only published sheets (the admin's whole-sheet lock, or an apparatus the Scorer locked) and, on them, only the
 * Final-Submitted rows of a locked apparatus; the allow-listed shape (no judge email, slips without breakdown or
 * author); the filters; every row ranked, a named category with its tie-break draw.
 *
 *   node contract/scorepublic.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'scorepublic.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca';
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const DAY = 864e5;
const P = '/api/public/scores';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(4, 'Owls')]; // team 3's document is gone
  const score = (n, team, gender, ageGroup, type, playerScores, extra = {}) => ({
    _id: L.oid(`64d0000000000000000000a${n}`), competition: L.oid(COMP), gender, ageGroup, competitionType: type, teamId: L.oid(tid(team)),
    playerScores, isLocked: false, lockedApparatus: [], ...at(DAY - n * 1000), ...extra,
  });
  const ps = (p, apparatus, finalScore, extra = {}) => ({
    playerId: L.oid(pid(p)), playerName: `P${p}`, apparatus, finalScore, averageMarks: finalScore, panelSize: 3, time: '1:30',
    judgeScores: { seniorJudge: finalScore, judge1: finalScore, judge2: finalScore }, isFinalized: true, ...extra,
  });
  const slip = { judgeRole: 'J1', total: 9, executionScore: 4, breakdown: { execution: 4 }, judgeAccountId: L.oid('64a0000000000000000000b1'), attribution: 'recorded', editCount: 0 };
  s.scores = [
    // the admin froze the whole sheet: every Final-Submitted row
    score(1, 1, 'Male', 'Under14', 'Competition I', [
      ps(1, 'Pole Mallakhamb', 9, { judgeSlips: [slip] }),
      ps(2, 'Pole Mallakhamb', 8.5, { isFinalized: false }),
      ps(3, 'Rope Mallakhamb', 8),
    ], { isLocked: true, judgeDetails: [{ judgeName: 'Jo', judgeType: 'Senior Judge', email: 'jo@x.io', phone: '1' }] }),
    // the Scorer locked Pole only: the Rope row is held back
    score(2, 2, 'Male', 'Under14', 'Competition I', [ps(4, 'Pole Mallakhamb', 9), ps(5, 'Rope Mallakhamb', 9.5)], { lockedApparatus: ['Pole Mallakhamb'] }),
    // a team whose document is gone
    score(3, 3, 'Male', 'Under14', 'Competition I', [ps(6, 'Rope Mallakhamb', 7)], { lockedApparatus: ['Rope Mallakhamb'], judgeDetails: { seniorJudge: { name: 'Jo' } } }),
    // published but nothing Final-Submitted: left out
    score(4, 4, 'Male', 'Under14', 'Competition I', [ps(7, 'Pole Mallakhamb', 6, { isFinalized: false })], { isLocked: true }),
    // not published
    score(5, 4, 'Male', 'Under12', 'Competition I', [ps(8, 'Pole Mallakhamb', 9.9)]),
    score(6, 1, 'Female', 'Under12', 'Competition II', [ps(9, 'Pole Mallakhamb', 8.8)], { isLocked: true }),
    { ...score(7, 1, 'Male', 'Under14', 'Competition I', [ps(1, 'Pole Mallakhamb', 5)], { isLocked: true }), competition: L.oid(COMP_A) },
  ];
  s.tiebreakdraws = [{
    _id: L.oid('64d0000000000000000000b1'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1', apparatus: 'Pole Mallakhamb',
    groupKey: 'g1', order: [L.oid(pid(4)), L.oid(pid(1))], tiedScore: 9, notes: '', recordedBy: null, ...at(DAY),
  }];
  return s;
}

const get = (name, query) => ({ name, actor: 'anon', method: 'GET', path: `${P}${query}` });

const STEPS = [
  get('no meet', ''),
  get('a bad meet id', '?competitionId=nope'),
  get('a bad team id', `?competitionId=${COMP}&teamId=nope`),
  get('the whole meet', `?competitionId=${COMP}`),
  get('one category (its draw applies)', `?competitionId=${COMP}&gender=Male&ageGroup=Under14&competitionType=competition_1`),
  get('one apparatus', `?competitionId=${COMP}&apparatus=Rope%20Mallakhamb`),
  get('one team', `?competitionId=${COMP}&teamId=${tid(2)}`),
  get('an empty team id is no filter', `?competitionId=${COMP}&teamId=&gender=Female`),
  get('another meet', `?competitionId=${COMP_A}`),
];

recordSteps({
  label: 'scorepublic',
  script: 'scorepublic.js',
  out: OUT,
  mongoPort: 27206,
  nodePort: 5179,
  db: 'twin_test_scorepublic_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
