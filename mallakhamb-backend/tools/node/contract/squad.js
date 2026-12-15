#!/usr/bin/env node
'use strict';
/**
 * Coach squad oracle (Stage 4 wave 4b, registration R2a): Node's real server in production (contract/login.js's
 * settings) answering the coach's POST /api/coaches/add-player, DELETE /remove-player/:playerId, GET /search-players
 * and POST /team/:teamId/register-competition: contract/squad.json.
 *
 * Add-player checks the athlete's own gender, the COP age rule, the level hold and the squad size, stores apparatus in
 * one shape (a flat list spread over the meet's types; Competition II/III kept from the engine, not the coach), and
 * re-posting an athlete moves them in place.
 *
 *   node contract/squad.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'squad.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const DAY = 864e5;
const POLE = 'Pole Mallakhamb';
const ROPE = 'Rope Mallakhamb';
const HANG = 'Hanging Mallakhamb';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.coaches.push(
    { _id: L.oid(C2), firstName: 'Dee', lastName: 'Coach', email: 'dee@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) },
    { _id: L.oid('64a0000000000000000000c3'), firstName: 'Nora', lastName: 'Noteam', email: 'nora@x.io', phone: '9000000003', password: L.hash('Coach-Pass-3'), isActive: true, ...at(DAY) },
  );
  const team = (n, name, coach, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY), ...extra });
  s.teams = [team(1, 'Tigers', C1), team(2, 'Hawks', C2), team(4, 'Cubs', C1, { ...at(2 * DAY) })];
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const entry = (t, coach, players = [], extra = {}) => ({ _id: sid(), team: L.oid(tid(t)), coach: L.oid(coach), players, isSubmitted: false, paymentStatus: 'pending', isActive: true, ...extra });
  const place = (p, ageGroup, gender, extra = {}) => ({ _id: sid(), player: L.oid(p), ageGroup, gender, ...extra });
  const meet = (n, name, level, status, startIn, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: 'Pune', year: 2026, status, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + startIn + DAY),
    competitionTypes: ['competition_1', 'competition_2'], admins: [], ageGroups: [], customAgeGroups: [], registeredTeams: [], playerFee: 500, isDeleted: false, ...at(n * 1000), ...extra,
  });
  s.competitions = [
    meet(1, 'Pune Open', 'district', 'upcoming', 5 * DAY, {
      maxTeamSize: 4,
      ageGroups: [{ _id: sid(), gender: 'Male', ageGroup: 'Under14' }, { _id: sid(), gender: 'Female', ageGroup: 'Under12' }, { _id: sid(), gender: 'Male', ageGroup: 'Under18' }],
      registeredTeams: [
        entry(1, C1, [
          // the engine put Pat in the Competition II final; a re-post keeps it
          place(pid(2), 'Under14', 'Male', { apparatus: { competition_1: [POLE], competition_2: [ROPE] } }),
          place('64a00000000000000000ee01', 'Under14', 'Male'), place('64a00000000000000000ee02', 'Under14', 'Male'), place('64a00000000000000000ee03', 'Under14', 'Male'),
        ]),
        entry(2, C2),
      ],
    }),
    meet(2, 'Gender Meet', 'district', 'upcoming', 6 * DAY, {
      competitionTypes: ['competition_1'],
      apparatusByGender: { competition_1: { Male: [POLE, ROPE], Female: [ROPE] } },
      apparatusConfig: { competition_1: [POLE, ROPE] },
      registeredTeams: [entry(1, C1)],
    }),
    meet(3, 'Done Meet', 'district', 'completed', -10 * DAY, { registeredTeams: [entry(1, C1)] }),
    meet(4, 'Gone Meet', 'district', 'upcoming', 5 * DAY, { isDeleted: true, registeredTeams: [entry(1, C1)] }),
    meet(5, 'State Meet', 'state', 'upcoming', 7 * DAY),
    meet(6, 'Legacy Meet', 'state', 'upcoming', 8 * DAY, { legacyFinals: true, registeredTeams: [entry(1, C1)] }),
  ];
  const kid = (n, first, gender, dob, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Kid', loginId: `${first.toLowerCase()}.kid.010110`, emailType: 'none', gender,
    dateOfBirth: L.date(Date.parse(dob)), password: L.hash(`Player-Pass-${n}`), isActive: true, levelTeams: [], ...at(DAY * (10 - n)), ...extra,
  });
  s.players = [
    ...s.players,
    kid(1, 'Pia', 'Female', '2015-02-03', { team: L.oid(tid(1)) }),
    kid(2, 'Pat', 'Male', '2013-05-06', { team: L.oid(tid(1)) }),
    kid(3, 'Raj', 'Male', '2013-05-06', { team: L.oid(tid(2)) }),
    kid(4, 'Kai', 'Male', '2013-05-06', { team: L.oid(tid(1)), levelTeams: [{ level: 'district', team: L.oid(tid(2)), setAt: L.date(L.NOW - DAY), via: 'coach' }] }),
    kid(5, 'Om', 'Male', '2000-01-01', { team: L.oid(tid(1)) }),
    kid(6, 'Ira', 'Male', '2010-05-06', { team: L.oid(tid(1)) }),
    kid(7, 'Lia', 'Female', '2016-05-06', { team: L.oid(tid(1)) }),
    kid(8, 'Ved', 'Male', '2013-07-01', { team: L.oid(tid(1)) }),
  ];
  return s;
}

const co = (name, method, p, body, actor = 'coach') => ({ name, actor, method, path: p, userType: 'coach', ...(body !== undefined ? { body } : {}) });
const add = (meet, p, ageGroup, gender, apparatus) => ({ competitionId: mid(meet), playerId: pid(p), ageGroup, gender, ...(apparatus !== undefined ? { apparatus } : {}) });
const A = '/api/coaches/add-player';
const R = (meet, p) => `/api/coaches/remove-player/${p}?competitionId=${mid(meet)}`;
const S = (meet, q) => `/api/coaches/search-players?competitionId=${mid(meet)}${q === undefined ? '' : `&query=${q}`}`;
const REG = (t) => `/api/coaches/team/${tid(t)}/register-competition`;

const STEPS = [
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach with no team: signs in', actor: 'nora', method: 'POST', path: L.P.coach, body: { email: 'nora@x.io', password: 'Coach-Pass-3' } },
  // ---- add-player: the checks
  co('add: nothing', 'POST', A, { competitionId: mid(1) }),
  co('add: apparatus not a name or a list', 'POST', A, add(1, 1, 'Under12', 'Female', 7)),
  co('add: an unknown apparatus', 'POST', A, add(1, 1, 'Under12', 'Female', ['Bars'])),
  co('add: no meet', 'POST', A, { playerId: pid(1), ageGroup: 'Under12', gender: 'Female' }),
  co('add: a coach with no team', 'POST', A, add(1, 1, 'Under12', 'Female'), 'nora'),
  co('add: a deleted meet', 'POST', A, add(4, 1, 'Under12', 'Female')),
  co('add: a meet the team is not in', 'POST', A, add(5, 1, 'Under12', 'Female')),
  co('add: a finished meet (locked)', 'POST', A, add(3, 1, 'Under12', 'Female')),
  co('add: no such player', 'POST', A, add(1, 9, 'Under12', 'Female')),
  co('add: the wrong gender', 'POST', A, add(1, 1, 'Under14', 'Male')),
  co('add: too old', 'POST', A, add(1, 5, 'Under14', 'Male')),
  co('add: not on the team', 'POST', A, add(1, 3, 'Under14', 'Male')),
  co('add: another team at this level', 'POST', A, add(1, 4, 'Under14', 'Male')),
  co('add: a full squad', 'POST', A, add(1, 8, 'Under14', 'Male')),
  // ---- add-player: the writes
  co('add: a flat apparatus list (spread over the types, II dropped)', 'POST', A, add(1, 1, 'Under12', 'Female', [POLE, ROPE])),
  co('add: one name, a higher group', 'POST', A, add(1, 6, 'Under18', 'Male', POLE)),
  co('add: Pat again, moved (II kept from the engine)', 'POST', A, add(1, 2, 'Under18', 'Male', { 'Competition I': [ROPE], competition_2: [POLE], competition_9: [POLE] })),
  co('add: none of it offered for women', 'POST', A, add(2, 7, 'Under12', 'Female', [HANG, POLE])),
  co('add: only what the meet runs for women', 'POST', A, add(2, 7, 'Under12', 'Female', [ROPE, POLE])),
  co('add: no apparatus at all', 'POST', A, add(2, 2, 'Under14', 'Male')),
  co('add: a meet scored before the engine keeps II', 'POST', A, add(6, 1, 'Under12', 'Female', { competition_1: [POLE], competition_2: [ROPE] })),
  co('add: a flat list on a meet scored before the engine (every type)', 'POST', A, add(6, 7, 'Under12', 'Female', [ROPE])),
  // ---- remove-player
  co('remove: a coach with no team', 'DELETE', R(1, pid(1)), undefined, 'nora'),
  co('remove: a meet the team is not in', 'DELETE', R(5, pid(1))),
  co('remove', 'DELETE', R(1, pid(1))),
  co('remove: not in the squad', 'DELETE', R(1, pid(1))),
  // ---- search
  co('search: everyone on the team at this level', 'GET', S(1)),
  co('search: a name', 'GET', S(1, 'ia')),
  co('search: regex characters are literal', 'GET', S(1, 'p.a')),
  co('search: a coach with no team', 'GET', S(1, 'a'), undefined, 'nora'),
  co('search: a meet at another level', 'GET', S(5)),
  // ---- register-competition
  co('register: no such team', 'POST', REG(9), { competitionId: mid(5) }),
  co('register: another coach\'s team', 'POST', REG(2), { competitionId: mid(5) }),
  co('register: no such meet', 'POST', REG(4), { competitionId: '64e00000000000000000e0ff' }),
  co('register: already entered', 'POST', REG(1), { competitionId: mid(1) }),
  co('register', 'POST', REG(4), { competitionId: mid(5) }),
  co('register: a finished meet (locked)', 'POST', REG(4), { competitionId: mid(3) }),
];

recordSteps({
  label: 'squad',
  script: 'squad.js',
  out: OUT,
  mongoPort: 27168,
  nodePort: 5140,
  db: 'twin_test_squad_e2e',
  collections: ['competitions', 'players', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
