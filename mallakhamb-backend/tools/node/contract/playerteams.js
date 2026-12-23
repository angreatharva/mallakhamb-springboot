#!/usr/bin/env node
'use strict';
/**
 * Player teams oracle (Stage 4 wave 4b, registration R3c): Node's real server in production (contract/login.js's
 * settings, email captured to e2e_outbox) answering the athlete's GET /api/players/teams, GET /api/players/team and
 * POST /api/players/team/join, and the coach's POST and DELETE /api/teams/:id/players: contract/playerteams.json.
 *
 * Joining with a level (given, or the meet's) makes the team the athlete's there, finally; without one it is only
 * allowed while they are on no other team. A coach adds or removes athletes on their own active team.
 *
 *   node contract/playerteams.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'playerteams.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd${String(n).padStart(2, '0')}`;
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const DAY = 864e5;
const KIDS = ['', 'Ana', 'Ben', 'Cal', 'Dan', 'Eve', 'Fay', 'Gus', 'Hal', 'Ivy'];

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.coaches.push({ _id: L.oid(C2), firstName: 'Dee', lastName: '', email: 'dee@x.io', password: L.hash('Coach-Pass-2'), isActive: true, ...at(DAY) });
  const team = (n, name, coach, ms, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(ms), ...extra });
  s.teams = [
    team(1, 'Tigers', C1, 5 * DAY, { description: 'Pune club' }),
    team(2, 'Hawks', C1, 4 * DAY),
    team(3, 'Lions', C2, 3 * DAY),
    team(4, 'Hidden', C1, 2 * DAY, { isActive: false }),
    team(5, 'Eagles', C2, DAY),
  ];
  const hold = (level, t) => ({ level, team: L.oid(tid(t)), setAt: L.date(L.NOW - DAY), setByType: 'coach', via: 'seed' });
  const kid = (n, gender, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: KIDS[n], lastName: 'Kid', loginId: `${KIDS[n].toLowerCase()}.kid.010110`, emailType: 'self', email: `${KIDS[n].toLowerCase()}@x.io`, gender,
    dateOfBirth: L.date(Date.parse('2013-05-06')), password: L.hash(`Player-Pass-${n}`), isActive: true, levelTeams: [], ...at(DAY * (10 - n)), ...extra,
  });
  s.players = [
    ...s.players,
    kid(1, 'Female', { emailType: 'none', email: undefined }),
    kid(2, 'Male', { team: L.oid(tid(1)), levelTeams: [hold('district', 2)] }),
    kid(3, 'Male', { team: L.oid(tid(3)) }),
    kid(4, 'Male'),
    kid(5, 'Female'),
    kid(6, 'Female', { isActive: false }),
    kid(7, 'Male', { team: L.oid(tid(3)) }),
    kid(8, 'Male', { team: L.oid(tid(1)), levelTeams: [hold('district', 1)] }),
    kid(9, 'Female', { team: L.oid(tid(1)) }),
  ];
  delete s.players.find((p) => p.loginId === 'ana.kid.010110').email;
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const entry = (t, coach, extra = {}) => ({ _id: sid(), team: L.oid(tid(t)), coach: L.oid(coach), players: [], isSubmitted: false, paymentStatus: 'pending', isActive: true, ...extra });
  const meet = (n, name, level, registeredTeams, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: 'Pune', year: 2026, status: 'upcoming',
    startDate: L.date(L.NOW + 5 * DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1'], admins: [], ageGroups: [], customAgeGroups: [],
    playerFee: 500, isDeleted: false, registeredTeams, ...at(DAY), ...extra,
  });
  s.competitions = [
    ...s.competitions,
    meet(1, 'District Meet', 'district', [entry(1, C1), entry(3, C2, { isActive: false })]),
    meet(2, 'State Meet', 'state', [entry(2, C1)]),
    meet(3, 'Gone Meet', 'district', [entry(5, C2)], { isDeleted: true }),
  ];
  return s;
}

const as = (actor, userType) => (name, method, p, body, extra = {}) => ({ name, actor, method, path: p, userType, ...(body !== undefined ? { body } : {}), ...extra });
const ana = as('ana', 'player');
const ben = as('ben', 'player');
const cal = as('cal', 'player');
const dan = as('dan', 'player');
const coach = as('coach', 'coach');
const inMeet = (n) => ({ sendHeaders: { 'x-competition-id': mid(n) } });
const signIn = (actor, n) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: L.P.player, body: { identifier: `${KIDS[n].toLowerCase()}.kid.010110`, password: `Player-Pass-${n}` } });
const T = (n) => `/api/teams/${tid(n)}/players`;

const STEPS = [
  signIn('ana', 1), signIn('ben', 2), signIn('cal', 3), signIn('dan', 4),
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // the coach's socket (Stage 5): a roster change is sent to the coach the team answers to
  { name: 'coach: a socket', socket: 'connect', as: 'coach', actor: 'coach', auth: { token: '<token>' } },
  // ---- teams to choose from
  ana('teams: every active team, newest first, coach populated', 'GET', '/api/players/teams'),
  ana('teams: entered at district (active entries, meets not deleted)', 'GET', '/api/players/teams?level=district'),
  ana('teams: entered at state', 'GET', '/api/players/teams?level=state'),
  ana('teams: a level with none', 'GET', '/api/players/teams?level=national'),
  ana('teams: a repeated level is no level', 'GET', '/api/players/teams?level=state&level=district'),
  // ---- the athlete's team in a meet
  ana('team: no meet', 'GET', '/api/players/team'),
  ana('team: none yet', 'GET', '/api/players/team', undefined, inMeet(1)),
  ben('team: held at the meet\'s level by another team', 'GET', '/api/players/team', undefined, inMeet(1)),
  ben('team: no hold at the level, their own team', 'GET', '/api/players/team', undefined, inMeet(2)),
  // ---- joining
  ana('join: nothing given', 'POST', '/api/players/team/join', {}),
  ana('join: a bad team id', 'POST', '/api/players/team/join', { teamId: 'nope' }),
  ana('join: a bad meet id and level', 'POST', '/api/players/team/join', { teamId: tid(1), competitionId: 'x', level: 'galaxy' }),
  ana('join: no such team', 'POST', '/api/players/team/join', { teamId: tid(9) }),
  ana('join: no level, no team yet (the coach gets the Player ID)', 'POST', '/api/players/team/join', { teamId: ` ${tid(1)} ` }),
  ana('team: now Tigers', 'GET', '/api/players/team', undefined, inMeet(1)),
  ana('join: the same team again (no second mail)', 'POST', '/api/players/team/join', { teamId: tid(1) }),
  cal('join: not a level', 'POST', '/api/players/team/join', { teamId: tid(1), level: 'galaxy' }),
  cal('join: no level, on another team', 'POST', '/api/players/team/join', { teamId: tid(1) }),
  dan('join: at a level', 'POST', '/api/players/team/join', { teamId: tid(2), level: 'state' }),
  dan('join: the meet\'s level', 'POST', '/api/players/team/join', { teamId: tid(5), competitionId: mid(1) }),
  dan('join: a level another team holds', 'POST', '/api/players/team/join', { teamId: tid(1), level: 'state' }),
  dan('join: the level they hold, again', 'POST', '/api/players/team/join', { teamId: tid(2), level: 'state' }),
  // ---- the coach's roster
  coach('add: no player', 'POST', T(1), {}),
  coach('add: a bad team id', 'POST', '/api/teams/nope/players', { playerId: pid(5) }),
  coach('add: another coach\'s team', 'POST', T(3), { playerId: pid(5) }),
  coach('add: a hidden team', 'POST', T(4), { playerId: pid(5) }),
  coach('add: an inactive player', 'POST', T(1), { playerId: pid(6) }),
  coach('add: no such player', 'POST', T(1), { playerId: pid(99) }),
  coach('add: on another team', 'POST', T(1), { playerId: pid(7) }),
  coach('add', 'POST', T(1), { playerId: pid(5) }),
  coach('add: already on the team', 'POST', T(1), { playerId: pid(5) }),
  coach('remove: not on the team', 'DELETE', T(1), { playerId: pid(7) }),
  coach('remove: final at a level', 'DELETE', T(1), { playerId: pid(8) }),
  coach('remove: no such player', 'DELETE', T(1), { playerId: pid(99) }),
  coach('remove: a bad player id', 'DELETE', T(1), { playerId: 'x' }),
  coach('remove', 'DELETE', T(1), { playerId: pid(9) }),
  coach('remove: held at a level by another team only', 'DELETE', T(1), { playerId: pid(2) }),
  ana('add: a player is refused', 'POST', T(1), { playerId: pid(5) }),
];

recordSteps({
  label: 'playerteams',
  script: 'playerteams.js',
  out: OUT,
  mongoPort: 27172,
  nodePort: 5144,
  db: 'twin_test_playerteams_e2e',
  collections: ['players', 'auditlogs', 'e2e_outbox', 'emailsendlogs'],
  unorderedDocs: ['emailsendlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
