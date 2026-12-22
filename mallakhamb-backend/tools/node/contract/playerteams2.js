#!/usr/bin/env node
'use strict';
/**
 * Player teams oracle, part 2 (Stage 4, registration): Node's real server in production (contract/login.js's settings)
 * answering the Super Admin's player-team search, correct, conflicts (list, resolve) and history
 * (/api/superadmin/player-teams/...), and the one-step transfer (GET /api/superadmin/fix/transfer/preview,
 * POST /api/superadmin/fix/transfer): contract/playerteams2.json. The sibling detail and remove-entries routes are
 * contract/playerteamsadmin.js.
 *
 *   node contract/playerteams2.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'playerteams2.json');
const mid = (n) => `64e000000000000000000e${String(n).padStart(2, '0')}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const pid = (n) => `64a00000000000000000ee${String(n).padStart(2, '0')}`;
const cid = (n) => `64c20000000000000000c00${n}`;
const C1 = '64a0000000000000000000c1';
const DAY = 864e5;
const PT = '/api/superadmin/player-teams';
const FIX = '/api/superadmin/fix/transfer';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const team = (n, name, extra = {}) => ({ _id: L.oid(tid(n)), name, coach: L.oid(C1), coCoaches: [], isActive: true, ...at(n * DAY), ...extra });
  s.teams = [team(1, 'Tigers'), team(2, 'Hawks'), team(3, 'Lions', { isActive: false }), team(4, 'Eagles')];
  const hold = (level, t) => ({ level, team: L.oid(tid(t)), setAt: L.date(L.NOW - 3 * DAY), setByType: 'coach', via: 'squad-entry' });
  const player = (n, firstName, lastName, gender, dob, teamN, levelTeams, extra = {}) => ({
    _id: L.oid(pid(n)), firstName, lastName, gender, dateOfBirth: L.date(Date.parse(dob)), password: L.hash('Player-Pass-1'), isActive: true,
    team: teamN ? L.oid(tid(teamN)) : null, levelTeams, ...at(DAY), ...extra,
  });
  s.players = [
    ...s.players,
    player(1, 'Ana', 'Kid', 'Female', '2015-05-06', 1, [hold('district', 1)], { loginId: 'ana.kid.060515', email: 'ana@x.io' }),
    player(2, 'Ben', 'Ray', 'Male', '2012-01-02', 1, [hold('district', 1)]),
    player(3, 'Cara', 'Dee', 'Female', '2013-03-03', null, []),
    player(4, 'Dev', 'Lee', 'Male', '2011-04-04', 1, [hold('district', 1), hold('state', 1)]),
    player(5, 'Eli', 'Fox', 'Male', '2012-05-05', 1, []),
    player(6, 'Fay', 'Gul', 'Female', '2012-06-06', 1, [hold('zonal', 1)]),
    player(7, 'Gus', 'Hal', 'Male', '2012-07-07', 1, [hold('district', 1)], { loginId: 'gus.hal.070712' }),
    player(8, 'Hana', 'Ito', 'Female', '2017-08-08', 1, []),
    player(9, 'Ivy', 'Jo', 'Female', '2012-09-09', 1, [hold('state', 1)]),
    player(10, 'Jay', 'Kay', 'Male', '2012-10-10', 1, []),
    player(11, 'Kim', 'Lam', 'Male', '2012-11-11', 2, []),
    player(13, 'Leo', 'Mo', 'Male', '2012-01-13', 2, []),
    player(14, 'Raj', 'Nu', 'Male', '2012-01-14', 2, []),
    player(15, 'Sam', 'Ox', 'Male', '2012-01-15', 2, []),
    // a Player ID the dot would match as any character: not found when the dot is literal
    player(16, 'Anya', 'Ray', 'Female', '2015-01-01', null, [], { loginId: 'ana-kid.010115' }),
    player(12, 'Zoe', 'O&#x27;Neil', 'Female', '2014-12-12', 9, [], { email: 'zoe@x.io' }),
    // 21 namesakes: a search returns 20, by first then last name
    ...Array.from({ length: 21 }, (_, i) => player(70 + i, 'Max', `Many${String(21 - i).padStart(2, '0')}`, 'Male', '2012-01-01', null, [])),
  ];
  let sub = 0;
  const sid = () => L.oid(`64b00000000000000000b${String(++sub).padStart(3, '0')}`);
  const P = (n, gender, ageGroup) => ({ player: L.oid(pid(n)), gender, ageGroup });
  const entry = (t, players, extra = {}) => ({ _id: sid(), team: L.oid(tid(t)), coach: L.oid(C1), players, isSubmitted: false, paymentStatus: 'pending', isActive: true, ...extra });
  const meet = (n, name, level, start, registeredTeams, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: `Place ${n}`, year: 2026, status: 'upcoming',
    startDate: L.date(Date.parse(start)), endDate: L.date(Date.parse(start) + DAY), competitionTypes: ['competition_1'],
    admins: [], ageGroups: [], customAgeGroups: [], playerFee: 500, isDeleted: false, registeredTeams, ...at(DAY), ...extra,
  });
  const gus = P(7, 'Male', 'Under14');
  s.competitions = [
    ...s.competitions,
    meet(1, 'District Open', 'district', '2027-01-10', [entry(1, [P(1, 'Female', 'Under12')])]),
    meet(2, 'District Past', 'district', '2026-11-01', [entry(1, [P(2, 'Male', 'Under14'), P(1, 'Female', 'Under12')], { isSubmitted: true, paymentStatus: 'completed' })]),
    meet(3, 'State Open', 'state', '2027-01-20', [entry(1, [P(4, 'Male', 'Under16')])]),
    meet(5, 'Transfer A', 'district', '2027-03-10', [entry(1, [gus, P(10, 'Male', 'Under14')], { isSubmitted: true, paymentStatus: 'completed' })], { maxTeamSize: 6 }),
    meet(6, 'Transfer B', 'district', '2027-03-20', [entry(1, [gus]), entry(2, [11, 13, 14, 15].map((n) => P(n, 'Male', 'Under14')))], { maxTeamSize: 4 }),
    meet(7, 'Transfer Past', 'district', '2026-10-01', [entry(1, [gus], { isSubmitted: true, paymentStatus: 'completed' })]),
    meet(8, 'Transfer State', 'state', '2027-04-01', [entry(1, [gus])]),
    meet(9, 'Transfer Deleted', 'district', '2027-04-10', [entry(1, [gus])], { isDeleted: true }),
    // Gus entered for another team at the level: not part of a move from Tigers
    meet(11, 'Transfer Other', 'district', '2027-03-30', [entry(4, [gus])]),
    meet(10, 'Hana Meet', 'district', '2027-05-01', [entry(1, [P(8, 'Female', 'Under10')])]),
  ];
  const row = (n, p, name) => ({ _id: L.oid(`64d000000000000000010${String(n).padStart(3, '0')}`), playerId: L.oid(pid(p)), playerName: name, apparatus: 'Pole Mallakhamb', finalScore: 7 + n / 10 });
  const sheet = (n, m, t, playerScores) => ({
    _id: L.oid(`64d00000000000000000000${n}`), competition: L.oid(mid(m)), gender: 'Male', ageGroup: 'Under14', competitionType: 'Competition I', teamId: L.oid(tid(t)),
    playerScores, isLocked: false, lockedApparatus: [], ...at(DAY),
  });
  s.scores = [
    sheet(1, 5, 1, [row(1, 7, 'Gus Hal'), row(2, 10, 'Jay Kay')]),
    sheet(2, 6, 1, [row(3, 7, 'Gus Hal')]),
    sheet(3, 6, 2, [row(4, 11, 'Kim Lam')]),
  ];
  const side = (t, comps = []) => ({ team: L.oid(tid(t)), competitions: comps.map((m) => L.oid(mid(m))), firstEnteredAt: null });
  const conflict = (n, p, level, teams, ageMs, extra = {}) => ({
    _id: L.oid(cid(n)), player: L.oid(pid(p)), level, teams, resolved: false, resolvedAt: null, resolvedBy: null, resolvedTeam: null, ...at(ageMs), ...extra,
  });
  s.playerteamconflicts = [
    conflict(1, 5, 'district', [side(1, [1]), side(2)], 6 * DAY),
    conflict(2, 6, 'zonal', [side(1), side(2, [3])], 5 * DAY),
    conflict(3, 2, 'district', [side(1, [2]), side(4)], 4 * DAY),
    conflict(4, 99, 'state', [side(1), side(9)], 3 * DAY),
    conflict(5, 1, 'state', [side(2)], 2 * DAY, { resolved: true, resolvedAt: L.date(L.NOW - DAY), resolvedTeam: L.oid(tid(2)) }),
  ];
  const log = (n, adminType, adminId, action, resourceId, details, ageMs) => ({
    _id: L.oid(`64c30000000000000000a00${n}`), adminId: L.oid(adminId), adminType, action, resource: 'player', resourceId, details, createdAt: L.date(L.NOW - ageMs), __v: 0,
  });
  s.auditlogs = [
    log(1, 'coach', C1, 'PLAYER_TEAM_SET', pid(1), { level: 'district', team: tid(1), via: 'squad-entry' }, 5 * DAY),
    log(2, 'coach', C1, 'WALK_IN_DIFFERENT_CHILD', pid(12), { level: 'district', namesake: 'Zoe Oneil', namesakeTeam: tid(2) }, 4 * DAY),
    log(3, 'superadmin', '64a0000000000000000000a2', 'PLAYER_TEAM_CORRECTED', pid(99), { level: 'state', from: tid(1), to: tid(9), team: tid(9), reason: 'Old fix' }, 3 * DAY),
    log(4, 'superadmin', '64a0000000000000000000a2', 'LOGIN', null, {}, 2 * DAY),
  ];
  return s;
}

const sa = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const CORRECT = (n) => `${PT}/players/${pid(n)}/correct`;
const RESOLVE = (n) => `${PT}/conflicts/${cid(n)}/resolve`;
const preview = (q) => `${FIX}/preview?${new URLSearchParams(q)}`;
const why = 'Entered for the wrong team';

const STEPS = [
  { name: 'super: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'admin: search, not a super admin', actor: 'admin', method: 'GET', path: `${PT}/players?q=kid`, userType: 'admin' },
  { name: 'admin: transfer, not a super admin', actor: 'admin', method: 'POST', path: FIX, userType: 'admin', body: { playerId: pid(7), toTeamId: tid(2), level: 'district', reason: why } },

  sa('search: no q', 'GET', `${PT}/players`),
  sa('search: one letter', 'GET', `${PT}/players?q=a`),
  sa('search: blanks', 'GET', `${PT}/players?q=%20%20%20`),
  sa('search: q too long', 'GET', `${PT}/players?q=${'x'.repeat(81)}`),
  sa('search: q twice', 'GET', `${PT}/players?q=an&q=be`),
  sa('search: by last name', 'GET', `${PT}/players?q=KID`),
  sa('search: first and last name', 'GET', `${PT}/players?q=ana%20k`),
  sa('search: by Player ID, dot literal', 'GET', `${PT}/players?q=ana.kid`),
  sa('search: entity-coded name, unknown team', 'GET', `${PT}/players?q=neil`),
  sa('search: 20 of 21, sorted', 'GET', `${PT}/players?q=many`),

  sa('conflicts: before', 'GET', `${PT}/conflicts`),
  sa('correct: bad id, no level, team or reason', 'POST', `${PT}/players/x/correct`, {}),
  sa('correct: bad level, short trimmed reason', 'POST', CORRECT(1), { level: 'galaxy', teamId: tid(2), reason: '  abcd  ' }),
  sa('correct: no such team', 'POST', CORRECT(1), { level: 'district', teamId: tid(8), reason: why }),
  sa('correct: no such player', 'POST', CORRECT(98), { level: 'district', teamId: tid(2), reason: why }),
  sa('correct: still entered for the old team in an open meet', 'POST', CORRECT(1), { level: 'district', teamId: tid(2), reason: why }),
  sa('correct: replace (old team follows, conflict closed)', 'POST', CORRECT(2), { level: 'district', teamId: tid(2), reason: `  ${why}  ` }),
  sa('correct: again (already with)', 'POST', CORRECT(2), { level: 'district', teamId: tid(2), reason: why }),
  sa('correct: set a first level team (old team was none)', 'POST', CORRECT(3), { level: 'state', teamId: tid(2), reason: why }),
  sa('correct: replace (old team stays, held at another level)', 'POST', CORRECT(4), { level: 'district', teamId: tid(4), reason: why }),
  sa('correct: to a deleted team', 'POST', CORRECT(9), { level: 'national', teamId: tid(3), reason: why }),

  sa('resolve: bad id, no team', 'POST', `${PT}/conflicts/x/resolve`, {}),
  sa('resolve: no such conflict', 'POST', `${PT}/conflicts/${cid(9)}/resolve`, { teamId: tid(1) }),
  sa('resolve: a team not in the conflict', 'POST', RESOLVE(1), { teamId: tid(4) }),
  sa('resolve: player gone', 'POST', RESOLVE(4), { teamId: tid(1) }),
  sa('resolve: another team already held', 'POST', RESOLVE(2), { teamId: tid(2) }),
  sa('resolve: the held team', 'POST', RESOLVE(2), { teamId: tid(1) }),
  sa('resolve: no team yet (set)', 'POST', RESOLVE(1), { teamId: tid(2) }),
  sa('resolve: already resolved', 'POST', RESOLVE(1), { teamId: tid(2) }),
  sa('conflicts: after', 'GET', `${PT}/conflicts`),

  sa('preview: nothing', 'GET', `${FIX}/preview`),
  sa('preview: bad team id', 'GET', preview({ playerId: pid(7), toTeamId: 'x', level: 'district' })),
  sa('preview: no such player', 'GET', preview({ playerId: pid(98), toTeamId: tid(2), level: 'district' })),
  sa('preview: a deleted team', 'GET', preview({ playerId: pid(7), toTeamId: tid(3), level: 'district' })),
  sa('preview: no level', 'GET', preview({ playerId: pid(7), toTeamId: tid(2) })),
  sa('preview: already with', 'GET', preview({ playerId: pid(7), toTeamId: tid(1), level: 'district' })),
  sa('preview: open, full and finished meets', 'GET', preview({ playerId: pid(7), toTeamId: tid(2), level: 'district' })),
  sa('preview: not a level (no team there)', 'GET', preview({ playerId: pid(7), toTeamId: tid(2), level: 'galaxy' })),
  sa('transfer: no reason', 'POST', FIX, { playerId: pid(7), toTeamId: tid(2), level: 'district' }),
  sa('transfer: a full squad', 'POST', FIX, { playerId: pid(7), toTeamId: tid(2), level: 'district', reason: why }),
  sa('transfer: one meet (new registration, new score sheet; team kept)', 'POST', FIX, { playerId: pid(7), toTeamId: tid(2), level: 'district', competitionIds: [mid(5)], reason: why }),
  sa('transfer: the rest, full squad allowed (existing sheet; team corrected)', 'POST', FIX, { playerId: pid(7), toTeamId: tid(2), level: 'district', overrideLimit: true, reason: why }),
  sa('transfer: again (already with)', 'POST', FIX, { playerId: pid(7), toTeamId: tid(2), level: 'district', reason: why }),
  sa('transfer: from the old single team', 'POST', FIX, { playerId: pid(8), toTeamId: tid(4), level: 'district', reason: why }),
  sa('transfer: no team at the level (nothing moves)', 'POST', FIX, { playerId: pid(9), toTeamId: tid(4), level: 'district', reason: why }),
  sa('transfer: not a level', 'POST', FIX, { playerId: pid(5), toTeamId: tid(4), level: 'galaxy', reason: why }),

  sa('history: bad filters', 'GET', `${PT}/history?level=galaxy&teamId=x&playerId=x&page=0`),
  sa('history: all', 'GET', `${PT}/history`),
  sa('history: one player', 'GET', `${PT}/history?playerId=${pid(2)}`),
  sa('history: one level', 'GET', `${PT}/history?level=state`),
  sa('history: one team (team, from or to)', 'GET', `${PT}/history?teamId=${tid(1)}`),
  sa('history: page 2', 'GET', `${PT}/history?page=2`),
];

recordSteps({
  label: 'playerteams2',
  script: 'playerteams2.js',
  out: OUT,
  mongoPort: 27217,
  nodePort: 5190,
  db: 'twin_test_playerteams2_e2e',
  collections: ['players', 'competitions', 'playerteamconflicts', 'scores', 'auditlogs', 'teams'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
