#!/usr/bin/env node
'use strict';
/**
 * Competition menus oracle (Stage 4 wave 4a, competition C4a): Node's real server in production (contract/login.js's
 * settings) answering GET /api/auth/competitions/assigned for each role, the coach's and the player's open meets, and
 * the coach's select-competition and team-status: contract/competitionmenus.json.
 *
 *   node contract/competitionmenus.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'competitionmenus.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.admins[0] = { ...s.admins[0], competitions: [L.oid(mid(1)), L.oid(L.COMP_A), L.oid('64e00000000000000000e0ff')] };
  const entry = (team, extra = {}) => ({ team: L.oid(tid(team)), coach: L.oid('64a0000000000000000000c1'), players: [], isActive: true, ...extra });
  const meet = (n, name, level, status, startIn, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: 'Pune', year: 2026, status, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + startIn + DAY),
    admins: [], ageGroups: [], customAgeGroups: [], registeredTeams: [], playerFee: 500, isDeleted: false, ...at(n * 1000), ...extra,
  });
  s.competitions = [
    ...s.competitions,
    meet(1, 'Coach Meet', 'district', 'upcoming', 5 * DAY, { registeredTeams: [entry(1)], admins: [L.oid('64a0000000000000000000a1')] }),
    meet(2, 'Left Meet', 'district', 'upcoming', 3 * DAY, { registeredTeams: [entry(2, { isActive: false })] }),
    meet(3, 'State Meet', 'state', 'ongoing', -DAY / 2, { registeredTeams: [entry(3, { coach: L.oid('64a00000000000000000c0ff') })] }),
    meet(4, 'District Meet', 'district', 'upcoming', 8 * DAY, { registeredTeams: [entry(1)] }),
    meet(5, 'Done Meet', 'district', 'completed', -10 * DAY),
    meet(6, 'Old State Meet', 'state', 'upcoming', 9 * DAY, { registeredTeams: [entry(1)] }),
    meet(7, 'Gone Meet', 'district', 'upcoming', 4 * DAY, { isDeleted: true, registeredTeams: [entry(1)] }),
    // Pia's state team entered at district: not hers there (her district team is her old one)
    meet(8, 'District Mix', 'district', 'upcoming', 7 * DAY, { registeredTeams: [entry(3)] }),
    // the meet behind the judge's inactive seat: not theirs
    { ...meet(9, 'Unseated Meet', 'national', 'upcoming', 6 * DAY), _id: L.oid('64c0000000000000000000cc') },
  ];
  s.teams = [
    { _id: L.oid(tid(1)), name: 'Tigers', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(3 * DAY) },
    { _id: L.oid(tid(9)), name: 'Cubs', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(DAY) },
    { _id: L.oid(tid(8)), name: 'Old', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: false, ...at(DAY / 2) },
  ];
  // Pia: her old team at every level but state, where she chose another
  s.players[0] = { ...s.players[0], team: L.oid(tid(1)), levelTeams: [{ level: 'state', team: L.oid(tid(3)), setAt: L.date(L.NOW - DAY), via: 'coach' }] };
  return s;
}

const st = (name, actor, userType, method, p, body) => ({ name, actor, method, path: p, userType, ...(body !== undefined ? { body } : {}) });
const A = '/api/auth/competitions/assigned';

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'player: signs in', actor: 'player', method: 'POST', path: L.P.player, body: { identifier: 'kid@x.test', password: 'Player-Pass-1' } },
  { name: 'player with no team: signs in', actor: 'pat', method: 'POST', path: L.P.player, body: { identifier: 'pat.two.020210', password: 'Player-Pass-2' } },
  { name: 'judge: signs in', actor: 'judge', method: 'POST', path: L.P.judge, body: { email: 'judge@x.test', password: 'Judge-Pass-1' } },
  // ---- assigned
  st('assigned: the super admin (every meet, deleted left out)', 'super', 'superadmin', 'GET', A),
  st('assigned: an admin (hers)', 'admin', 'admin', 'GET', A),
  st('assigned: a coach (active entries)', 'coach', 'coach', 'GET', A),
  st('assigned: a player (a team per level)', 'player', 'player', 'GET', A),
  st('assigned: a player with no team', 'pat', 'player', 'GET', A),
  st('assigned: a judge (seats)', 'judge', 'judge', 'GET', A),
  { name: 'assigned: signed out', actor: 'anon', method: 'GET', path: A },
  // ---- open meets
  st('coach: open meets (upcoming, soonest first)', 'coach', 'coach', 'GET', '/api/coaches/competitions/open'),
  st('player: open meets (upcoming and running, cached)', 'player', 'player', 'GET', '/api/players/competitions/open'),
  st('player: open meets again', 'player', 'player', 'GET', '/api/players/competitions/open'),
  st('admin: the player route refused', 'admin', 'admin', 'GET', '/api/players/competitions/open'),
  // ---- the coach's context
  st('coach: select a meet', 'coach', 'coach', 'POST', '/api/coaches/select-competition', { competitionId: mid(1) }),
  st('coach: select nothing', 'coach', 'coach', 'POST', '/api/coaches/select-competition', {}),
  st('coach: select a finished meet (locked)', 'coach', 'coach', 'POST', '/api/coaches/select-competition', { competitionId: mid(5) }),
  st('coach: team status', 'coach', 'coach', 'GET', `/api/coaches/competition/team-status?competitionId=${mid(1)}`),
  st('coach: team status, no meet', 'coach', 'coach', 'GET', '/api/coaches/competition/team-status'),
  st('admin: the coach route refused', 'admin', 'admin', 'GET', '/api/coaches/competitions/open'),
];

recordSteps({
  label: 'competitionmenus',
  script: 'competitionmenus.js',
  out: OUT,
  mongoPort: 27160,
  nodePort: 5136,
  db: 'twin_test_competitionmenus_e2e',
  collections: ['competitions'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
