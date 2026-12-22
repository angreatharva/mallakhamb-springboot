#!/usr/bin/env node
'use strict';
/**
 * Teams oracle (Stage 4 wave 4a, module team): Node's real server in production (contract/login.js's settings)
 * answering GET/POST /api/teams and GET/PUT/DELETE /api/teams/:id, GET /api/teams/:id/stats, as a main coach, a
 * co-coach, another coach, an admin and a player use them: contract/teams.json.
 *
 * TeamService caches a team's detail (team:<id>) and a coach's list (teams:coach:<id>:{}) for 5 minutes and drops
 * them on every write, so reads after writes show whether Java invalidates the same keys. The roster reads both
 * Player.team and Player.levelTeams (rosterFilter). The routes' own validate() keys its details by err.param, which
 * express-validator 7 no longer sets.
 *
 *   node contract/teams.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps, watcher } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'teams.json');
const cid = (n) => `64a0000000000000000000c${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a0000000000000000000d${n}`;
const T = '/api/teams';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  const coach = (n, first) => ({
    _id: L.oid(cid(n)), firstName: first, lastName: 'Coach', email: `${first.toLowerCase()}@x.io`, phone: `900000000${n}`,
    password: L.hash(`Coach-Pass-${n}`), isActive: true, ...base,
  });
  s.coaches = [...s.coaches, coach(2, 'Co'), coach(3, 'Other'), coach(4, 'Dee')];
  const team = (n, name, coachN, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(cid(coachN)), coCoaches: [], isActive: true, stateUnit: null, sex: null, teamAgeGroup: null, ...base, ...extra });
  s.teams = [
    team(1, 'Tigers', 1, { coCoaches: [L.oid(cid(2))], description: 'The first team' }),
    team(2, 'Cubs', 1, { createdAt: L.date(L.NOW - 1e5) }),
    team(3, 'Old', 1, { isActive: false }),
    team(4, 'Hawks', 3, { coCoaches: [L.oid(cid(4))] }),
  ];
  const player = (n, first, gender, extra = {}) => ({
    _id: L.oid(pid(n)), firstName: first, lastName: 'Roster', loginId: `${first.toLowerCase()}.roster.010110`, emailType: 'self', email: `${first.toLowerCase()}@kid.io`,
    password: L.hash(`Player-Pass-${n}`), gender, dateOfBirth: L.date(Date.parse('2014-01-01')), isActive: true, levelTeams: [], ...base, ...extra,
  });
  s.players = [
    ...s.players.map((p, i) => (i === 0 ? { ...p, team: L.oid(tid(1)) } : p)),
    player(5, 'Ana', 'Female', { team: L.oid(tid(1)), ageGroup: 'Under12' }),
    player(6, 'Ben', 'Male', { team: L.oid(tid(1)), levelTeams: [{ level: 'district', team: L.oid(tid(1)), setAt: L.date(L.NOW - 5e5), via: 'coach' }] }),
    player(7, 'Cal', 'Male', { team: L.oid(tid(4)) }),
    // on Tigers only through a level team (rosterFilter's second branch)
    player(8, 'Dia', 'Female', { levelTeams: [{ level: 'state', team: L.oid(tid(1)), setAt: L.date(L.NOW - 4e5), via: 'coach' }] }),
  ];
  return s;
}

const step = (name, actor, method, p, body, userType = 'coach') => ({ name, actor, method, path: p, userType, ...(body !== undefined ? { body } : {}) });
const signIn = (name, actor, email, password) => ({ name, actor, method: 'POST', path: L.P.coach, body: { email, password } });

const STEPS = [
  signIn('coach: signs in', 'coach', 'coach@x.test', 'Coach-Pass-1'),
  signIn('co-coach: signs in', 'co', 'co@x.io', 'Coach-Pass-2'),
  signIn('other coach: signs in', 'other', 'other@x.io', 'Coach-Pass-3'),
  // the coaches' sockets (Stage 5): team events go to the coach the team answers to
  { name: 'coach: a socket', socket: 'connect', as: 'coach', actor: 'coach', auth: { token: '<token>' } },
  { name: 'co-coach: a socket', socket: 'connect', as: 'co', actor: 'co', auth: { token: '<token>' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'player: signs in', actor: 'player', method: 'POST', path: L.P.player, body: { identifier: 'kid@x.test', password: 'Player-Pass-1' } },
  // ---- reads
  step('coach: own teams', 'coach', 'GET', T),
  step('co-coach: the main coach’s teams', 'co', 'GET', T),
  step('other coach: own teams', 'other', 'GET', T),
  step('player: the list is for coaches', 'player', 'GET', T, undefined, 'player'),
  step('admin: the list is for coaches', 'admin', 'GET', T, undefined, 'admin'),
  step('coach: not an id', 'coach', 'GET', `${T}/nope`),
  step('coach: a team with its roster', 'coach', 'GET', `${T}/${tid(1)}`),
  step('coach: the same team again (cached)', 'coach', 'GET', `${T}/${tid(1)}`),
  step('other coach: another coach’s team', 'other', 'GET', `${T}/${tid(1)}`),
  // a profile change does not drop the team cache: the cached detail keeps the old coach name
  step('coach: renames themself', 'coach', 'PUT', '/api/auth/me', { firstName: 'Cyril' }),
  step('coach: the cached team, old coach name', 'coach', 'GET', `${T}/${tid(1)}`),
  step('admin: a team', 'admin', 'GET', `${T}/${tid(2)}`, undefined, 'admin'),
  step('player: a team', 'player', 'GET', `${T}/${tid(4)}`, undefined, 'player'),
  step('coach: an inactive team', 'coach', 'GET', `${T}/${tid(3)}`),
  step('coach: no such team', 'coach', 'GET', `${T}/64f00000000000000000f0ff`),
  step('coach: a 12-character id (an ObjectId to Mongoose)', 'coach', 'GET', `${T}/abcdefghijkl`),
  step('coach: stats', 'coach', 'GET', `${T}/${tid(1)}/stats`),
  step('coach: stats of an empty team', 'coach', 'GET', `${T}/${tid(2)}/stats`),
  step('coach: stats of an inactive team', 'coach', 'GET', `${T}/${tid(3)}/stats`),
  step('coach: stats, not an id', 'coach', 'GET', `${T}/nope/stats`),
  // ---- create
  step('coach: create, no name', 'coach', 'POST', T, {}),
  step('coach: create, too short', 'coach', 'POST', T, { name: ' ab ' }),
  step('coach: create, bad coach id', 'coach', 'POST', T, { name: 'Lions', coachId: 'x' }),
  step('coach: create, a name they have', 'coach', 'POST', T, { name: 'Tigers' }),
  step('coach: create', 'coach', 'POST', T, { name: '  Lions   &  Co ', description: ' <b>Pride</b> ', coach: cid(3), isActive: false }),
  step('coach: the list shows it', 'coach', 'GET', T),
  step('coach: create, the name of an inactive team (unique index)', 'coach', 'POST', T, { name: 'Old' }),
  step('co-coach: create (as themself)', 'co', 'POST', T, { name: 'Co Team' }),
  step('co-coach: the list now', 'co', 'GET', T),
  step('player: create refused', 'player', 'POST', T, { name: 'Kids' }, 'player'),
  // ---- update
  step('coach: update, a name they have', 'coach', 'PUT', `${T}/${tid(1)}`, { name: 'Cubs' }),
  step('coach: update, isActive not a boolean', 'coach', 'PUT', `${T}/${tid(1)}`, { isActive: 'maybe' }),
  step('coach: update, too long a description', 'coach', 'PUT', `${T}/${tid(1)}`, { description: 'x'.repeat(501) }),
  step('coach: the list before the update (cached)', 'coach', 'GET', T),
  step('coach: update', 'coach', 'PUT', `${T}/${tid(1)}`, { name: ' Tigers Two ', description: 'Fast & "keen"', coach: cid(3), isActive: true, stateUnit: 'MH' }),
  step('coach: the team after the update', 'coach', 'GET', `${T}/${tid(1)}`),
  step('coach: the list after the update', 'coach', 'GET', T),
  step('coach: update, same name', 'coach', 'PUT', `${T}/${tid(2)}`, { name: 'Cubs' }),
  step('coach: rename to an inactive team’s name (unique index)', 'coach', 'PUT', `${T}/${tid(2)}`, { name: 'Old' }),
  step('coach: update, a bad sex', 'coach', 'PUT', `${T}/${tid(2)}`, { sex: 'Other' }),
  step('co-coach: updates the main coach’s team', 'co', 'PUT', `${T}/${tid(2)}`, { description: 'By the co-coach' }),
  step('other coach: update someone else’s team', 'other', 'PUT', `${T}/${tid(1)}`, { description: 'Mine now' }),
  step('coach: update an inactive team', 'coach', 'PUT', `${T}/${tid(3)}`, { description: 'Back' }),
  // updateTeam has no id validator: Mongoose's CastError answers
  step('coach: update, not an id', 'coach', 'PUT', `${T}/nope`, { description: 'x' }),
  // ---- delete
  step('coach: delete, not an id', 'coach', 'DELETE', `${T}/nope`),
  step('coach: delete a team with players', 'coach', 'DELETE', `${T}/${tid(1)}`),
  step('other coach: delete someone else’s team', 'other', 'DELETE', `${T}/${tid(2)}`),
  step('co-coach: delete the main coach’s team', 'co', 'DELETE', `${T}/${tid(2)}`),
  step('coach: the team before the delete (cached)', 'coach', 'GET', `${T}/${tid(2)}`),
  step('coach: delete', 'coach', 'DELETE', `${T}/${tid(2)}`),
  step('coach: delete again', 'coach', 'DELETE', `${T}/${tid(2)}`),
  step('coach: the deleted team', 'coach', 'GET', `${T}/${tid(2)}`),
  step('coach: the list after the delete', 'coach', 'GET', T),
  // ---- the coach routes (coach.routes.js): no escape, no duplicate check, no cache drop
  step('coach routes: create, no name', 'coach', 'POST', '/api/coaches/team', { name: '   ' }),
  step('coach routes: create', 'coach', 'POST', '/api/coaches/team', { name: ' Panthers <b> ', description: ' Big & bold ', isActive: false, coach: cid(3), coCoaches: [cid(2)] }),
  step('coach routes: a name they have (unique index)', 'coach', 'POST', '/api/coaches/team', { name: 'Tigers Two' }),
  step('coach routes: the coach’s teams, newest first', 'coach', 'GET', '/api/coaches/teams'),
  step('teams: the cached list misses the new team', 'coach', 'GET', T),
  step('co-coach: coach routes, their own teams', 'co', 'GET', '/api/coaches/teams'),
  signIn('coach 4 (co-coach of Hawks): signs in', 'dee', 'dee@x.io', 'Coach-Pass-4'),
  step('coach 4: coach routes, the main coach’s teams', 'dee', 'GET', '/api/coaches/teams'),
  step('player: coach routes refused', 'player', 'GET', '/api/coaches/teams', undefined, 'player'),
  // ---- the player's team at a level (player.routes.js)
  { name: 'player 6: signs in', actor: 'ben', method: 'POST', path: L.P.player, body: { identifier: 'ben@kid.io', password: 'Player-Pass-6' } },
  step('player: no level', 'player', 'GET', '/api/players/team/level', undefined, 'player'),
  step('player: an unknown level', 'player', 'GET', '/api/players/team/level?level=galaxy', undefined, 'player'),
  step('player: two levels', 'player', 'GET', '/api/players/team/level?level=state&level=zonal', undefined, 'player'),
  step('player: none chosen, the old team suggested', 'player', 'GET', '/api/players/team/level?level=state', undefined, 'player'),
  step('player 6: the team held at a level', 'ben', 'GET', '/api/players/team/level?level=district', undefined, 'player'),
  step('player 6: a held level repeated with another', 'ben', 'GET', '/api/players/team/level?level=district&level=zonal', undefined, 'player'),
  step('player 6: no team at another level, the old team suggested', 'ben', 'GET', '/api/players/team/level?level=national', undefined, 'player'),
  step('coach: the player route refused', 'coach', 'GET', '/api/players/team/level?level=state'),
];

recordSteps({
  label: 'teams',
  script: 'teams.js',
  out: OUT,
  mongoPort: 27148,
  nodePort: 5130,
  db: 'twin_test_teams_e2e',
  collections: ['teams', 'players', 'coaches', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
