#!/usr/bin/env node
'use strict';
/**
 * Finals reads oracle (Stage 4 wave 4d, qualification Q1): Node's real server in production (contract/login.js's
 * settings) answering the five finals reads (qualification.service.js list / forPlayer / forCoach and
 * qualification.controller.js forPublic): contract/finalsreads.json.
 *
 * The admin's and the Super Admin's lists (every final, its label, status, blockers and people), the public list
 * (finalized finals with qualifiers, a short shape), the coach's own qualifiers and the player's finals.
 *
 *   node contract/finalsreads.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'finalsreads.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca';
const GONE = '64c0000000000000000000ee';
const C1 = '64a0000000000000000000c1';
const KID = '64a0000000000000000000d1';
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const qid = (n) => `64d00000000000000000aa${String(n).padStart(2, '0')}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name, coach = C1) => ({ _id: L.oid(tid(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...at(DAY) });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks', '64a0000000000000000000c2'), team(4, ''), team(5, 'Eagles')]; // team 3's document is gone; team 5 is only ever tied
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing',
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2', 'competition_3'],
    admins: [], ageGroups: [], customAgeGroups: [{ key: 'CustomVeterans35', label: 'Veterans 35+', minAge: 35, maxAge: null }], isDeleted: false,
    registeredTeams: [{ team: L.oid(tid(2)), coach: L.oid('64a0000000000000000000c2') }, { team: L.oid(tid(1)), coach: L.oid(C1) }], ...at(DAY),
  }];
  const who = (p, team, rank, score, sourceAgeGroup, extra = {}) => ({
    player: L.oid(p), team: team ? L.oid(tid(team)) : null, playerName: `P-${p.slice(-2)}`, rank, score, sourceAgeGroup, ...extra,
  });
  const q = (n, competitionType, gender, ageGroup, apparatus, extra = {}) => ({
    _id: L.oid(qid(n)), competition: L.oid(COMP), competitionType, gender, ageGroup, ...(apparatus === undefined ? {} : { apparatus }),
    status: 'set', qualifiers: [], tied: [], skipped: [], slices: [], waitingFor: [], withdrawn: [], drawOrders: [],
    computedAt: L.date(L.NOW - DAY), finalizedAt: null, finalizedBy: null, frozenAt: null, staleSince: null, staleNote: '', ...at(DAY), ...extra,
  });
  s.qualifications = [
    // finalized, with a replacement, a team whose document is gone, a capped player and a withdrawal
    q(1, 'competition_3', 'Male', 'Under14', 'Pole Mallakhamb', {
      finalizedAt: L.date(L.NOW - 3600e3), finalizedBy: L.oid('64a0000000000000000000a1'),
      qualifiers: [who(pid(1), 1, 1, 9.25, 'Under14'), who(pid(2), 2, 2, 9, 'Under14'), who(pid(3), 3, 3, 8.5, 'Under14', { replacement: true })],
      skipped: [who(pid(4), 1, 4, 8.25, 'Under14', { reason: 'team_cap' })],
      withdrawn: [{ player: L.oid(pid(5)), at: L.date(L.NOW - 7200e3), by: null, reason: 'injured' }],
    }),
    // waiting on Competition I, with its slices; a custom age group (its label from the key: the meet is not at hand)
    q(2, 'competition_2', 'Female', 'CustomVeterans35', null, {
      status: 'waiting', waitingFor: ['Veterans 35: Pole not finished'], slices: [{ ageGroup: 'CustomVeterans35', status: 'waiting', waitingFor: ['x'] }],
    }),
    // stale, nobody qualified, its own note
    q(3, 'competition_3', 'Male', 'Under12', 'Rope Mallakhamb', { staleSince: L.date(L.NOW - 600e3), staleNote: 'A Rope score changed.' }),
    // stale with no note: the default one
    q(4, 'competition_3', 'Female', 'Under12', 'Rope Mallakhamb', { staleSince: L.date(L.NOW - 600e3), qualifiers: [who(pid(6), 1, 1, 8, 'Under12')] }),
    // started (finalized, then a score saved); the player account is in it
    q(5, 'competition_2', 'Male', 'AllAges', null, {
      finalizedAt: L.date(L.NOW - DAY), frozenAt: L.date(L.NOW - 1800e3),
      qualifiers: [who(KID, 1, 1, 27.5, 'Under14'), who(pid(7), 2, 2, 27, 'Under16')],
    }),
    // a tie for the last place, no reason given, a team-less person
    q(6, 'competition_2', 'Female', 'Under14', null, { status: 'waiting_draw', tied: [who(pid(8), null, 3, 8, 'Under14'), who(pid(9), 4, 3, 8, 'Under14'), who('64a00000000000000000dd10', 5, 3, 8, 'Under14')] }),
    // finalized, only team 2's player: not the coach's
    q(7, 'competition_3', 'Female', 'Under16', 'Pole Mallakhamb', { finalizedAt: L.date(L.NOW - DAY), qualifiers: [who(pid(2), 2, 1, 9, 'Under16')] }),
    // finalized but empty: not public
    q(8, 'competition_3', 'Female', 'Under16', 'Rope Mallakhamb', { finalizedAt: L.date(L.NOW - DAY) }),
    // an old document: only what was required, no apparatus key
    { _id: L.oid(qid(9)), competition: L.oid(COMP), competitionType: 'competition_3', gender: 'Female', ageGroup: 'Under10', status: 'waiting', ...at(DAY) },
    // other meets: the player account's finals (one finalized with a custom group, one whose meet is gone, one not finalized)
    { ...q(10, 'competition_2', 'Male', 'CustomVeterans35', null, { finalizedAt: L.date(L.NOW - DAY), qualifiers: [who(KID, 1, 1, 26, 'CustomVeterans35')] }), competition: L.oid(COMP) },
    { ...q(11, 'competition_3', 'Female', 'Under14', 'Rope Mallakhamb', { finalizedAt: L.date(L.NOW - DAY), qualifiers: [who(KID, 1, 2, 8.75, 'Under14')] }), competition: L.oid(COMP_A) },
    { ...q(12, 'competition_3', 'Female', 'Under14', 'Pole Mallakhamb', { finalizedAt: L.date(L.NOW - DAY), qualifiers: [who(KID, 1, 1, 9, 'Under14')] }), competition: L.oid(GONE) },
    { ...q(13, 'competition_3', 'Female', 'Under12', 'Pole Mallakhamb', { qualifiers: [who(KID, 1, 1, 9, 'Under12')] }), competition: L.oid(COMP_A) },
  ];
  return s;
}

const get = (name, actor, userType, p) => ({ name, actor, method: 'GET', path: p, ...(userType ? { userType } : {}) });

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'player: signs in', actor: 'kid', method: 'POST', path: L.P.player, body: { identifier: 'kid@x.test', password: 'Player-Pass-1' } },
  get('admin: the list', 'admin', 'admin', `/api/admin/finals?competitionId=${COMP}`),
  get('admin: a meet not theirs', 'admin', 'admin', `/api/admin/finals?competitionId=${COMP_A}`),
  get('super admin: no meet', 'super', 'superadmin', '/api/superadmin/finals'),
  get('super admin: a bad meet', 'super', 'superadmin', '/api/superadmin/finals?competitionId=nope'),
  get('super admin: the list', 'super', 'superadmin', `/api/superadmin/finals?competitionId=${COMP}`),
  get('super admin: a meet with none', 'super', 'superadmin', `/api/superadmin/finals?competitionId=${GONE}`),
  get('admin: refused on the Super Admin route', 'admin', 'admin', `/api/superadmin/finals?competitionId=${COMP}`),
  get('public: no meet', 'anon', null, '/api/public/finals'),
  get('public: a bad meet', 'anon', null, '/api/public/finals?competitionId=nope'),
  get('public: the finalized lists', 'anon', null, `/api/public/finals?competitionId=${COMP}`),
  get('public: another meet', 'anon', null, `/api/public/finals?competitionId=${COMP_A}`),
  get('coach: their qualifiers', 'coach', 'coach', `/api/coaches/finals?competitionId=${COMP}`),
  get('coach: a meet they are not in', 'coach', 'coach', `/api/coaches/finals?competitionId=${COMP_A}`),
  get('player: their finals', 'kid', 'player', '/api/players/finals'),
  get('player: refused on the coach route', 'kid', 'player', `/api/coaches/finals?competitionId=${COMP}`),
];

recordSteps({
  label: 'finalsreads',
  script: 'finalsreads.js',
  out: OUT,
  mongoPort: 27207,
  nodePort: 5180,
  db: 'twin_test_finalsreads_e2e',
  collections: [],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
