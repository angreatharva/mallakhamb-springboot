#!/usr/bin/env node
'use strict';
/**
 * Player teams admin oracle (Stage 4 wave 4b, registration R3e): Node's real server in production (contract/login.js's
 * settings) answering the Super Admin's GET /api/superadmin/player-teams/players/:playerId (a player's team at each
 * level, their squad entries, open conflicts) and POST .../remove-entries (out of the current team's squads at a level
 * in every meet still open): contract/playerteamsadmin.json.
 *
 *   node contract/playerteamsadmin.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'playerteamsadmin.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd${String(n).padStart(2, '0')}`;
const C1 = '64a0000000000000000000c1';
const DAY = 864e5;
const BASE = '/api/superadmin/player-teams/players';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(n * DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(4, 'Lions'), team(5, 'Eagles')];
  const hold = (level, t, extra = {}) => ({ level, team: L.oid(tid(t)), setAt: L.date(L.NOW - 3 * DAY), setByType: 'coach', via: 'squad-entry', ...extra });
  s.players = [
    ...s.players,
    { _id: L.oid(pid(1)), firstName: 'Ana', lastName: 'Kid', loginId: 'ana.kid.060515', email: 'ana@x.io', gender: 'Female', dateOfBirth: L.date(Date.parse('2015-05-06')),
      password: L.hash('Player-Pass-1'), isActive: true, team: L.oid(tid(1)), levelTeams: [hold('district', 1), hold('state', 2, { setByType: 'superadmin', via: 'superadmin-correction' })], ...at(DAY) },
    { _id: L.oid(pid(2)), firstName: 'Ben', lastName: 'O&#x27;Neil', loginId: '', gender: 'Male', dateOfBirth: L.date(Date.parse('2012-01-02')),
      password: L.hash('Player-Pass-2'), isActive: true, team: L.oid(tid(3)), levelTeams: [], ...at(DAY) },
    { _id: L.oid(pid(3)), firstName: 'Cal', lastName: 'Gone', gender: 'Male', password: L.hash('Player-Pass-3'), isActive: true, isDeleted: true, levelTeams: [hold('district', 1)], ...at(DAY) },
  ];
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const P = (n, gender, ageGroup) => ({ player: L.oid(pid(n)), gender, ageGroup });
  const entry = (t, players, extra = {}) => ({ _id: sid(), team: L.oid(tid(t)), coach: L.oid(C1), players, isSubmitted: false, paymentStatus: 'pending', isActive: true, ...extra });
  const ana = P(1, 'Female', 'Under12');
  const meet = (n, name, level, start, registeredTeams, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: `Place ${n}`, year: 2026, status: 'upcoming',
    startDate: L.date(Date.parse(start)), endDate: L.date(Date.parse(start) + DAY), competitionTypes: ['competition_1'],
    admins: [], ageGroups: [], customAgeGroups: [], playerFee: 500, isDeleted: false, registeredTeams, ...at(DAY), ...extra,
  });
  s.competitions = [
    ...s.competitions,
    meet(1, 'District Paid', 'district', '2027-01-10', [entry(1, [P(2, 'Male', 'Under14'), ana], { isSubmitted: true, paymentStatus: 'completed' })]),
    meet(2, 'District Open', 'district', '2027-02-10', [entry(1, [P(1, 'Female', 'Under10')]), entry(4, [P(2, 'Male', 'Under16')])]),
    meet(3, 'District Past', 'district', '2026-11-01', [entry(1, [ana])]),
    meet(4, 'District Other Team', 'district', '2027-03-10', [entry(4, [ana])]),
    meet(5, 'State Open', 'state', '2027-01-20', [entry(2, [ana], { paymentStatus: 'completed' })]),
    meet(6, 'District Deleted', 'district', '2027-01-15', [entry(1, [ana])], { isDeleted: true }),
    meet(7, 'District No End', 'district', '2027-04-10', [entry(1, [ana], { isSubmitted: true, paymentStatus: '' })], { endDate: undefined }),
    meet(8, 'State Tigers', 'state', '2027-05-10', [entry(1, [ana])]),
  ];
  for (const m of s.competitions) {
    if (m.endDate === undefined) delete m.endDate;
    for (const r of m.registeredTeams || []) if (r.paymentStatus === undefined) delete r.paymentStatus;
  }
  s.playerteamconflicts = [
    { _id: L.oid('64c20000000000000000c001'), player: L.oid(pid(1)), level: 'district', resolved: false, resolvedAt: null, resolvedBy: null, resolvedTeam: null,
      teams: [{ team: L.oid(tid(1)), competitions: [L.oid(mid(1)), L.oid(mid(2))], firstEnteredAt: null }, { team: L.oid(tid(9)), competitions: [], firstEnteredAt: null }, { team: L.oid(tid(5)), competitions: [L.oid(mid(4))], firstEnteredAt: null }], ...at(DAY) },
    { _id: L.oid('64c20000000000000000c002'), player: L.oid(pid(1)), level: 'state', resolved: true, resolvedAt: L.date(L.NOW - DAY), resolvedBy: null, resolvedTeam: L.oid(tid(2)),
      teams: [{ team: L.oid(tid(2)), competitions: [], firstEnteredAt: null }], ...at(2 * DAY) },
  ];
  return s;
}

const sa = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const RM = (n) => `${BASE}/${pid(n)}/remove-entries`;

const STEPS = [
  { name: 'super: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'admin: not a super admin', actor: 'admin', method: 'POST', path: RM(1), userType: 'admin', body: { level: 'district' } },
  sa('detail: a bad id', 'GET', `${BASE}/x`),
  sa('detail: a deleted player', 'GET', `${BASE}/${pid(3)}`),
  sa('detail: levels, entries (open, locked, other team, other level), conflicts', 'GET', `${BASE}/${pid(1)}`),
  sa('detail: no levels, no email or Player ID', 'GET', `${BASE}/${pid(2)}`),
  sa('remove: a bad id and no level', 'POST', `${BASE}/x/remove-entries`, {}),
  sa('remove: not a level', 'POST', RM(1), { level: 'galaxy' }),
  sa('remove: a deleted player', 'POST', RM(3), { level: 'district' }),
  sa('remove: no team at the level', 'POST', RM(2), { level: 'district' }),
  sa('remove: district (open meets of the current team only)', 'POST', RM(1), { level: 'district' }),
  sa('remove: district again (nothing left)', 'POST', RM(1), { level: 'district' }),
  sa('remove: state', 'POST', RM(1), { level: 'state' }),
  sa('detail: after', 'GET', `${BASE}/${pid(1)}`),
];

recordSteps({
  label: 'playerteamsadmin',
  script: 'playerteamsadmin.js',
  out: OUT,
  mongoPort: 27174,
  nodePort: 5146,
  db: 'twin_test_playerteamsadmin_e2e',
  collections: ['competitions', 'players', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
