#!/usr/bin/env node
'use strict';
/**
 * Judge-side panel oracle (Stage 4 wave 4b, panel P3): Node's real server in production (contract/login.js's settings)
 * answering a judge about their own seats: GET /api/judge/assignments, /competitions, /competition/:id, PUT
 * /competition/:id/set (a token and cookie for that meet), GET /teams/:teamId/players: contract/paneljudge.json.
 *
 *   node contract/paneljudge.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'paneljudge.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const COMP_DELETED = '64c0000000000000000000cd';
const T1 = '64f0000000000000000000f1';
const T2 = '64f0000000000000000000f2';
const T3 = '64f0000000000000000000f3';
const player = (n) => `64a0000000000000000000d${n}`;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  const [d1, d2] = s.players;
  Object.assign(d1, { team: L.oid(T1), ageGroup: 'Under12' });
  Object.assign(d2, { team: L.oid(T1), ageGroup: 'Under14' });
  s.players.push(
    { _id: L.oid(player(3)), firstName: 'Dee', lastName: 'Draft', gender: 'Male', ageGroup: 'Under14', team: L.oid(T1), isActive: true, levelTeams: [], ...base },
    { _id: L.oid(player(4)), firstName: 'Oz', gender: 'Male', team: L.oid(T2), isActive: true, levelTeams: [], ...base },
    { _id: L.oid(player(5)), firstName: 'Lev', lastName: 'Level', gender: 'Male', ageGroup: 'Under14', levelTeams: [{ level: 'state', team: L.oid(T1) }], isActive: true, ...base },
  );
  s.teams = [
    { _id: L.oid(T1), name: 'Tigers', coach: L.oid('64a0000000000000000000c1'), isActive: true, ...base },
    { _id: L.oid(T2), name: 'Lions', coach: L.oid('64a0000000000000000000c1'), isActive: true, ...base },
    { _id: L.oid(T3), name: 'Orphans', coach: L.oid('64a0000000000000000000cf'), isActive: true, ...base },
  ];
  const nationalCup = s.competitions.find((c) => c._id.$oid === COMP_A);
  nationalCup.registeredTeams = [
    {
      team: L.oid(T1), isSubmitted: true, isActive: true,
      players: [
        { player: L.oid(player(1)), gender: 'Male', ageGroup: 'Under14' },
        { player: L.oid(player(2)) },
        { player: L.oid(player(4)) },
        { player: L.oid(player(5)), ageGroup: 'Under16' },
      ],
    },
    { team: L.oid(T2), isSubmitted: false, players: [{ player: L.oid(player(4)) }] },
    { team: L.oid(T3), isSubmitted: true, isActive: false, players: [] },
  ];
  s.competitions.find((c) => c._id.$oid === COMP_B).registeredTeams = [{ team: L.oid(T3), isSubmitted: true, players: [] }];
  const score = (id, competitionType, playerScores) => ({
    _id: L.oid(`64d0000000000000000000a${id}`), competition: L.oid(COMP_A), teamId: L.oid(T1), gender: 'Male', ageGroup: 'Under14',
    competitionType, playerScores, ...base,
  });
  s.scores = [
    score(1, 'Competition I', [
      { playerId: L.oid(player(2)), judgeScores: { seniorJudge: 8.5, judge1: 0 }, isFinalized: false },
      { playerId: L.oid(player(1)), judgeScores: { seniorJudge: 0 }, judgeSlips: [{ judgeRole: 'SR_JUDGE' }], isFinalized: false },
      { judgeScores: { seniorJudge: 9 } },
      { playerId: L.oid(player(5)), judgeScores: { judge2: 5 } },
    ]),
    score(2, 'Competition II', [
      { playerId: L.oid(player(1)), judgeScores: { judge1: 6.4 }, isFinalized: true, finalScore: 7.25 },
      { playerId: L.oid(player(5)), judgeScores: {}, judgeSlips: [{ judgeRole: 'J3' }], isFinalized: false },
      { playerId: L.oid(player(2)), judgeScores: {}, isFinalized: true, finalScore: 6.1 },
    ]),
    { ...score(3, 'Competition I', [
      { playerId: L.oid(player(1)), judgeScores: { seniorJudge: 0, judge1: 0 }, judgeSlips: [{ judgeRole: 'SR_JUDGE' }], isFinalized: false },
    ]), gender: 'Female', ageGroup: 'Under16' },
  ];
  // the seats' ages differ, so "newest first" shows
  s.judgeassignments.forEach((a, i) => { a.createdAt = L.date(L.NOW - 864e5 + i * 6e4); });
  // a Scorer seat on the boys' Under14 panel too, and a seat at a meet whose document is missing
  s.judgeassignments.push(
    { _id: L.oid('64e0000000000000000000e7'), judgeAccount: L.oid('64a0000000000000000000b1'), competition: L.oid(COMP_A), competitionTypes: ['competition_2'], gender: 'Male', ageGroup: 'Under14', apparatus: null, judgeNo: 6, judgeType: 'Scorer', isActive: true, ...base },
    { _id: L.oid('64e0000000000000000000e8'), judgeAccount: L.oid('64a0000000000000000000b2'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', judgeNo: 2, judgeType: 'Judge 1', isActive: false, ...base },
  );
  return s;
}

const step = (actor) => (name, method, p) => ({ name, actor, method, path: p, userType: 'judge' });
const jo = step('jo');
const nia = step('nia');
const del = step('del');
const signIn = (actor, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: L.P.judge, body: { email, password } });
const players = (q = '') => `/api/judge/teams/${T1}/players${q}`;

const STEPS = [
  signIn('jo', 'judge@x.test', 'Judge-Pass-1'),
  signIn('nia', 'nopanel@x.test', 'Judge-Pass-2'),
  signIn('del', 'deleted@x.test', 'Judge-Pass-5'),
  // ---- my seats
  jo('assignments: every live seat, newest first, with its meet', 'GET', '/api/judge/assignments'),
  nia('assignments: none', 'GET', '/api/judge/assignments'),
  del('assignments: a deleted meet stays an id', 'GET', '/api/judge/assignments'),
  // ---- my meets
  jo('competitions: where I sit', 'GET', '/api/judge/competitions'),
  nia('competitions: none', 'GET', '/api/judge/competitions'),
  del('competitions: the deleted one left out', 'GET', '/api/judge/competitions'),
  // ---- one meet
  jo('details: not an id', 'GET', '/api/judge/competition/nope'),
  jo('details: a meet I sit in', 'GET', `/api/judge/competition/${COMP_B}`),
  jo('details: only an inactive seat there', 'GET', `/api/judge/competition/${COMP_C}`),
  jo('details: not seated', 'GET', `/api/judge/competition/${COMP}`),
  del('details: seated at a deleted meet', 'GET', `/api/judge/competition/${COMP_DELETED}`),
  // ---- switch meets
  jo('set: not an id', 'PUT', '/api/judge/competition/nope/set'),
  jo('set: not seated', 'PUT', `/api/judge/competition/${COMP}/set`),
  del('set: a deleted meet', 'PUT', `/api/judge/competition/${COMP_DELETED}/set`),
  jo('set: State Open', 'PUT', `/api/judge/competition/${COMP_B}/set`),
  jo('players: a team not entered at this meet', 'GET', players()),
  jo('set: National Cup', 'PUT', `/api/judge/competition/${COMP_A}/set`),
  // ---- a roster
  jo('players: not an id', 'GET', '/api/judge/teams/nope/players'),
  jo('players: no such team', 'GET', '/api/judge/teams/64f0000000000000000000ff/players'),
  jo('players: no category (the most specific seat)', 'GET', players()),
  jo('players: my Senior Judge seat, Competition I', 'GET', players('?gender=Male&ageGroup=Under14&competitionType=competition_1')),
  jo('players: Competition II by display name', 'GET', players('?gender=Male&ageGroup=Under14&competitionType=Competition%20II')),
  jo('players: a seat that scores nothing (Scorer)', 'GET', players('?gender=Female&ageGroup=Under16')),
  jo('players: by gender alone', 'GET', players('?gender=Female')),
  jo('players: a category I do not sit (falls back)', 'GET', players('?gender=Female&ageGroup=Under10')),
  jo('players: not submitted', 'GET', `/api/judge/teams/${T2}/players`),
  jo('players: withdrawn', 'GET', `/api/judge/teams/${T3}/players`),
  nia('players: no seat', 'GET', players()),
  // ---- the guard
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach: refused', actor: 'coach', method: 'GET', path: '/api/judge/assignments', userType: 'coach' },
];

recordSteps({
  label: 'paneljudge',
  script: 'paneljudge.js',
  out: OUT,
  mongoPort: 27177,
  nodePort: 5149,
  db: 'twin_test_paneljudge_e2e',
  collections: ['judgeassignments'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
