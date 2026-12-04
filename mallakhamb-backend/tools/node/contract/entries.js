#!/usr/bin/env node
'use strict';
/**
 * Entries oracle (Stage 4 wave 4b, registration R1): Node's real server in production (contract/login.js's settings)
 * answering /api/competitions/:competitionId/register (enter, withdraw), /teams/:teamId/players (add, remove an
 * athlete), /teams/:teamId (one entry) and /registrations (the list): contract/entries.json.
 *
 * Adding an athlete holds them for the team at the meet's level first (player-team.service.js ensureForEntry: a team
 * is final per level), then checks the COP age rule; both writes stand even when the add is then refused.
 *
 *   node contract/entries.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'entries.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.admins[0] = { ...s.admins[0], competitions: [L.oid(mid(1))] };
  s.coaches.push({ _id: L.oid(C2), firstName: 'Dee', lastName: 'Coach', email: 'dee@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) });
  const team = (n, name, coach, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY), ...extra });
  s.teams = [team(1, 'Tigers', C1), team(2, 'Hawks', C2), team(3, 'Lions', C1), team(4, 'Cubs', C1), team(5, 'Old', C1, { isActive: false }), team(6, 'Owls', C2)];
  // every subdocument with its _id, as Mongoose writes them (a hydrated read invents one for a row without)
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const entry = (t, coach, extra = {}) => ({ _id: sid(), team: L.oid(tid(t)), coach: L.oid(coach), players: [], isSubmitted: false, paymentStatus: 'pending', isActive: true, ...extra });
  const meet = (n, name, level, status, startIn, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: 'Pune', year: 2026, status, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + startIn + DAY),
    competitionTypes: ['competition_1'], admins: [], ageGroups: [], customAgeGroups: [], registeredTeams: [], playerFee: 500, isDeleted: false, ...at(n * 1000), ...extra,
  });
  s.competitions = [
    meet(1, 'Pune Open', 'district', 'upcoming', 5 * DAY, {
      ageGroups: [{ _id: sid(), gender: 'Male', ageGroup: 'Under14' }, { _id: sid(), gender: 'Female', ageGroup: 'Under12' }, { _id: sid(), gender: 'Male', ageGroup: 'Above18' }, { _id: sid(), gender: 'Male', ageGroup: 'Under10' }],
      registeredTeams: [
        entry(1, C1, { players: [{ _id: sid(), player: L.oid(pid(2)), ageGroup: 'Under14', gender: 'Male' }] }),
        entry(2, C2, { isSubmitted: true, players: [{ _id: sid(), player: L.oid(pid(3)), ageGroup: 'Under14', gender: 'Male' }] }),
        entry(3, C1, { paymentStatus: 'completed' }),
        entry(6, C2),
      ],
    }),
    meet(2, 'Running Meet', 'district', 'ongoing', -DAY / 2, { registeredTeams: [entry(1, C1)] }),
    meet(3, 'Done Meet', 'district', 'completed', -10 * DAY, { registeredTeams: [entry(1, C1)] }),
    meet(4, 'Gone Meet', 'district', 'upcoming', 5 * DAY, { isDeleted: true }),
    meet(5, 'State Meet', 'state', 'upcoming', 6 * DAY),
    meet(6, 'DSO Meet', 'dso', 'upcoming', 7 * DAY, { registeredTeams: [entry(1, C1)] }),
  ];
  const kid = (n, first, gender, dob, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Kid', loginId: `${first.toLowerCase()}.kid.010110`, emailType: 'none', gender,
    dateOfBirth: L.date(Date.parse(dob)), password: L.hash(`Player-Pass-${n}`), isActive: true, levelTeams: [], ...at(DAY), ...extra,
  });
  s.players = [
    ...s.players,
    kid(1, 'Pia', 'Female', '2015-02-03', { team: L.oid(tid(1)) }),
    kid(2, 'Pat', 'Male', '2013-05-06', { team: L.oid(tid(1)) }),
    kid(3, 'Raj', 'Male', '2013-05-06', { team: L.oid(tid(2)) }),
    kid(4, 'Kai', 'Male', '2013-05-06', { team: L.oid(tid(1)), levelTeams: [{ level: 'district', team: L.oid(tid(2)), setAt: L.date(L.NOW - DAY), via: 'coach' }, { level: 'dso', team: L.oid(tid(2)), setAt: L.date(L.NOW - DAY), via: 'coach' }] }),
    kid(5, 'Om', 'Male', '2000-01-01', { team: L.oid(tid(1)) }),
    kid(6, 'Ira', 'Male', '2013-05-06', { team: L.oid(tid(1)) }),
    // on the team by a level of their own only: their old single team is empty, and the hold fills it
    kid(7, 'Lia', 'Female', '2017-05-06', { team: null, levelTeams: [{ level: 'state', team: L.oid(tid(1)), setAt: L.date(L.NOW - DAY), via: 'coach' }] }),
  ];
  return s;
}

const co = (name, method, p, body) => ({ name, actor: 'coach', method, path: p, userType: 'coach', ...(body !== undefined ? { body } : {}) });
const C = '/api/competitions';
const reg = (m) => `${C}/${mid(m)}/register`;
const players = (m, t) => `${C}/${mid(m)}/teams/${tid(t)}/players`;
const add = (p, ageGroup, gender) => ({ playerId: pid(p), ageGroup, gender });

const STEPS = [
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'player: signs in', actor: 'player', method: 'POST', path: L.P.player, body: { identifier: 'kid@x.test', password: 'Player-Pass-1' } },
  // ---- enter a team
  co('enter: no team', 'POST', reg(1), {}),
  co('enter: not a team id', 'POST', reg(1), { teamId: 'nope', coachId: 'x' }),
  co('enter: not a meet id', 'POST', `${C}/nope/register`, { teamId: tid(4) }),
  co('enter: no such meet', 'POST', `${C}/64e00000000000000000e0ff/register`, { teamId: tid(4) }),
  co('enter: a deleted meet', 'POST', reg(4), { teamId: tid(4) }),
  co('enter: no such team', 'POST', reg(1), { teamId: '64f00000000000000000f0ff' }),
  co('enter: an inactive team', 'POST', reg(1), { teamId: tid(5) }),
  co('enter: another coach\'s team', 'POST', reg(1), { teamId: tid(2) }),
  co('enter: a running meet', 'POST', reg(2), { teamId: tid(4) }),
  co('enter: a finished meet (locked)', 'POST', reg(3), { teamId: tid(4) }),
  co('enter: already entered', 'POST', reg(1), { teamId: tid(1) }),
  co('enter', 'POST', reg(1), { teamId: tid(4), coachId: C2 }),
  co('enter: another meet', 'POST', reg(5), { teamId: tid(4) }),
  // ---- withdraw
  co('withdraw: not entered', 'DELETE', `${reg(5)}/${tid(1)}`),
  co('withdraw: another coach\'s entry', 'DELETE', `${reg(1)}/${tid(6)}`),
  co('withdraw: paid', 'DELETE', `${reg(1)}/${tid(3)}`),
  co('withdraw: a running meet', 'DELETE', `${reg(2)}/${tid(1)}`),
  co('withdraw', 'DELETE', `${reg(5)}/${tid(4)}`),
  // ---- add an athlete
  co('add: nothing', 'POST', players(1, 1), {}),
  co('add: bad values', 'POST', players(1, 1), { playerId: 'x', ageGroup: 'Under99', gender: 'X' }),
  co('add: a team not entered', 'POST', players(5, 1), add(1, 'Under12', 'Female')),
  co('add: a group the meet does not run', 'POST', players(1, 1), add(1, 'Under14', 'Female')),
  co('add: a submitted entry', 'POST', players(1, 2), add(3, 'Under14', 'Male')),
  co('add: another coach\'s squad', 'POST', players(1, 6), add(1, 'Under12', 'Female')),
  co('add: no such player', 'POST', players(1, 1), add(9, 'Under12', 'Female')),
  co('add: not on the team', 'POST', players(1, 1), add(3, 'Under14', 'Male')),
  co('add: with another team at this level', 'POST', players(1, 1), add(4, 'Under14', 'Male')),
  co('add: with another team at DSO', 'POST', players(6, 1), add(4, 'Under14', 'Male')),
  co('add: too old, more than one group to choose', 'POST', players(1, 1), add(6, 'Under10', 'Male')),
  co('add: no old team (the hold fills it)', 'POST', players(1, 1), add(7, 'Under12', 'Female')),
  co('add: too old (the level is held first)', 'POST', players(1, 1), add(5, 'Under14', 'Male')),
  co('add: already in the squad (the level is held first)', 'POST', players(1, 1), add(2, 'Under14', 'Male')),
  co('add', 'POST', players(1, 1), add(1, ' Under12 ', 'Female')),
  co('add: a higher group', 'POST', players(1, 1), add(6, 'Above18', 'Male')),
  // ---- remove an athlete
  co('remove: a submitted entry', 'DELETE', `${players(1, 2)}/${pid(3)}`),
  co('remove: another coach\'s squad', 'DELETE', `${players(1, 6)}/${pid(1)}`),
  co('remove', 'DELETE', `${players(1, 1)}/${pid(1)}`),
  co('remove: not in the squad', 'DELETE', `${players(1, 1)}/${pid(1)}`),
  // ---- one entry
  co('entry: the coach\'s own', 'GET', `${C}/${mid(1)}/teams/${tid(1)}`),
  co('entry: another coach\'s', 'GET', `${C}/${mid(1)}/teams/${tid(2)}`),
  co('entry: not entered', 'GET', `${C}/${mid(5)}/teams/${tid(1)}`),
  { name: 'entry: an admin of the meet', actor: 'admin', method: 'GET', path: `${C}/${mid(1)}/teams/${tid(2)}`, userType: 'admin' },
  { name: 'entry: an admin of another meet', actor: 'admin', method: 'GET', path: `${C}/${mid(2)}/teams/${tid(1)}`, userType: 'admin' },
  { name: 'entry: a player', actor: 'player', method: 'GET', path: `${C}/${mid(1)}/teams/${tid(1)}`, userType: 'player' },
  // ---- the list
  { name: 'list: the admin\'s meet', actor: 'admin', method: 'GET', path: `${C}/${mid(1)}/registrations`, userType: 'admin' },
  { name: 'list: a page of one', actor: 'admin', method: 'GET', path: `${C}/${mid(1)}/registrations?page=2&limit=1&status=x`, userType: 'admin' },
  { name: 'list: another meet', actor: 'admin', method: 'GET', path: `${C}/${mid(5)}/registrations`, userType: 'admin' },
  co('list: a coach', 'GET', `${C}/${mid(1)}/registrations`),
];

recordSteps({
  label: 'entries',
  script: 'entries.js',
  out: OUT,
  mongoPort: 27166,
  nodePort: 5139,
  db: 'twin_test_entries_e2e',
  collections: ['competitions', 'players', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
