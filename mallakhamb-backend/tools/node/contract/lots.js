#!/usr/bin/env node
'use strict';
/**
 * Running-order oracle (Stage 4 wave 4c, runningorder): Node's real server in production (contract/login.js's
 * settings) answering the admin, the Super Admin and the panel's judges on /lots: the stored order merged into the
 * submitted teams, the lot draw (only draws with one possible outcome, so the replay can compare them), team and
 * athlete re-sequencing, a final's one flat order, the seat checks and the lock: contract/lots.json.
 *
 *   node contract/lots.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps, watcher } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'lots.json');
const DAY = 864e5;
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const COMP_L = '64c0000000000000000000ee'; // closed long ago: writes are locked
const COMP_A = '64c0000000000000000000ca';
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const GONE = '64a00000000000000000ee01'; // an entry whose athlete's account was removed

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.coaches.push({ _id: L.oid(C2), firstName: 'Dee', lastName: 'Coach', name: 'Coach Dee', email: 'c2@x.test', password: L.hash('Coach-Pass-2'), isActive: true, ...base });
  s.teams = [[1, 'Tigers', C1], [2, 'Hawks', C2], [3, 'Lions', C1], [4, 'Late', C2]]
    .map(([n, name, coach]) => ({ _id: L.oid(T(n)), name, coach: L.oid(coach), coCoaches: [], isActive: true, ...base }));
  const kid = (n, firstName, gender) => ({ _id: L.oid(P(n)), firstName, lastName: 'Rao', gender, isActive: true, levelTeams: [], ...base });
  s.players.push(kid(1, 'Arun', 'Male'), kid(2, 'Bala', 'Male'), kid(4, 'Dev', 'Male'), kid(5, 'Eko', 'Male'), kid(6, 'Fia', 'Female'), kid(7, 'Gus', 'Male'));
  const place = (p, gender, ageGroup, finals = false) => ({
    player: p && L.oid(p), gender, ageGroup,
    apparatus: { competition_1: ['Pole Mallakhamb'], ...(finals ? { competition_2: ['Pole Mallakhamb'] } : {}) },
  });
  const meet = (id, name, extra) => ({
    _id: L.oid(id), name, level: 'district', place: 'Pune', year: 2026, status: 'upcoming',
    startDate: L.date(L.NOW + 5 * DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'],
    admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, ...base, ...extra,
  });
  s.competitions.push(
    meet(COMP, 'Admin Meet', {
      registeredTeams: [
        { team: L.oid(T(1)), coach: L.oid(C1), isSubmitted: true, isActive: true, players: [{ player: L.oid(P(1)), gender: 'Male', ageGroup: 'Under14' }, place(P(2), 'Male', 'Under14'), place(P(4), 'Male', 'Under14', true), place(null, 'Male', 'Under14')] },
        { team: L.oid(T(2)), coach: L.oid(C2), isSubmitted: true, isActive: true, players: [place(P(5), 'Male', 'Under14', true)] },
        { team: L.oid(T(3)), coach: L.oid(C1), isSubmitted: true, isActive: true, players: [place(P(6), 'Female', 'Under12', true), place(GONE, 'Male', 'Under16', true)] },
        { team: L.oid(T(4)), coach: L.oid(C2), isSubmitted: false, isActive: true, players: [place(P(7), 'Male', 'Under14')] },
      ],
    }),
    meet(COMP_L, 'Closed Meet', {
      status: 'completed', startDate: L.date(L.NOW - 40 * DAY), endDate: L.date(L.NOW - 39 * DAY),
      registeredTeams: [{ team: L.oid(T(3)), coach: L.oid(C1), isSubmitted: true, isActive: true, players: [place(P(6), 'Female', 'Under12')] }],
    }),
  );
  // orders already set: the boys' Under14 team-wise (Tigers' Dev not sequenced yet) and its final (Dev not in it yet)
  s.performanceorders = [
    {
      _id: L.oid('64e00000000000000000ab01'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1',
      teamOrder: [{ team: L.oid(T(2)), lotNo: 1, position: 0 }, { team: L.oid(T(1)), lotNo: 2, position: 1 }],
      playerOrders: [{ team: L.oid(T(1)), players: [{ player: L.oid(P(2)), lotNo: 1, position: 0 }, { player: L.oid(P(1)), lotNo: 2, position: 1 }] }],
      athleteOrder: [], lotsDrawnAt: L.date(L.NOW - DAY), lotsDrawnBy: L.oid('64a0000000000000000000a1'), lotsDrawnByName: 'Ada Admin',
      updatedBy: null, updatedByRole: '', updatedByName: '', ...base,
    },
    {
      _id: L.oid('64e00000000000000000ab02'), competition: L.oid(COMP), gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_2',
      teamOrder: [], playerOrders: [], athleteOrder: [{ player: L.oid(P(5)), team: L.oid(T(2)), lotNo: 1, position: 0 }],
      lotsDrawnAt: null, lotsDrawnBy: null, lotsDrawnByName: '', updatedBy: null, updatedByRole: '', updatedByName: '', ...base,
    },
    {
      // a final with a stale team order from before finals ran player-wise
      _id: L.oid('64e00000000000000000ab03'), competition: L.oid(COMP), gender: 'Female', ageGroup: 'Under12', competitionType: 'competition_2',
      teamOrder: [{ team: L.oid(T(3)), lotNo: 1, position: 0 }], playerOrders: [], athleteOrder: [],
      lotsDrawnAt: null, lotsDrawnBy: null, lotsDrawnByName: '', updatedBy: null, updatedByRole: '', updatedByName: '', ...base,
    },
  ];
  const seat = (n, judgeAccount, competition, gender, ageGroup, judgeType, competitionTypes) => ({
    _id: L.oid(`64e00000000000000000ac0${n}`), judgeAccount: L.oid(judgeAccount), competition: L.oid(competition), competitionTypes,
    gender, ageGroup, judgeNo: n, judgeType, isActive: true, ...base,
  });
  const [jo, nia, , , del] = s.judges.map((j) => j._id.$oid);
  s.judgeassignments.push(
    seat(1, jo, COMP, 'Male', 'Under14', 'Senior Judge', ['competition_1']),
    seat(2, nia, COMP, 'Male', 'Under14', 'Judge 1', ['competition_1']),
    seat(3, del, COMP, 'Female', 'Under12', 'Scorer', []),
    seat(4, del, COMP_L, 'Female', 'Under12', 'Scorer', []),
    seat(5, nia, COMP, 'Female', 'Under14', 'Scorer', ['competition_1']),
  );
  return s;
}

const q = (rest) => `?competitionId=${COMP}${rest ? `&${rest}` : ''}`;
const cat = (gender, ageGroup, competitionType) => ({ gender, ageGroup, competitionType });
const BOYS = cat('Male', 'Under14', 'competition_1');
const BOYS_FINAL = cat('Male', 'Under14', 'competition_2');
const GIRLS = cat('Female', 'Under12', 'competition_1');
const GIRLS_FINAL = cat('Female', 'Under12', 'competition_2');
const ad = (name, method, p, body) => ({ name, actor: 'admin', method, path: p, userType: 'admin', ...(body !== undefined ? { body } : {}) });
const sa = (name, method, p, body) => ({ name, actor: 'sam', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const judge = (actor) => (name, method, p, body) => ({ name, actor, method, path: p, userType: 'judge', ...(body !== undefined ? { body } : {}) });
const jo = judge('jo');
const nia = judge('nia');
const del = judge('del');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });

const STEPS = [
  signIn('admin', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  // a super admin's socket that watches the running-order broadcasts (Stage 5)
  ...watcher('sam', 'watch', [['Male', 'Under12', 'competition_1'], ['Male', 'Under12', 'competition_2'], ['Male', 'Under12', 'competition_3'], ['Male', 'Under14', 'competition_1'], ['Male', 'Under14', 'competition_2'], ['Male', 'Under14', 'competition_3'], ['Female', 'Under12', 'competition_1'], ['Female', 'Under12', 'competition_2'], ['Female', 'Under12', 'competition_3'], ['Female', 'Under14', 'competition_1'], ['Female', 'Under14', 'competition_2'], ['Female', 'Under14', 'competition_3']]),
  signIn('jo', L.P.judge, 'judge@x.test', 'Judge-Pass-1'),
  signIn('nia', L.P.judge, 'nopanel@x.test', 'Judge-Pass-2'),
  signIn('del', L.P.judge, 'deleted@x.test', 'Judge-Pass-5'),
  // ---- reading the order
  ad('read: no category', 'GET', `/api/admin/lots${q()}`),
  ad('read: bad values', 'GET', `/api/admin/lots${q('gender=X&ageGroup=Under99x&competitionType=nope')}`),
  ad('read: the stored order merged, an unsequenced athlete last', 'GET', `/api/admin/lots${q('gender=Male&ageGroup=Under14&competitionType=competition_1')}`),
  ad('read: a final by its display name, one flat order', 'GET', `/api/admin/lots${q('gender=Male&ageGroup=Under14&competitionType=Competition%20II')}`),
  ad('read: no order yet, values trimmed', 'GET', `/api/admin/lots${q('gender=%20Female%20&ageGroup=Under12&competitionType=competition_1')}`),
  ad('read: no team in the category', 'GET', `/api/admin/lots${q('gender=Male&ageGroup=Under10&competitionType=competition_1')}`),
  sa('read: Super Admin, no meet', 'GET', '/api/superadmin/lots?gender=Male&ageGroup=Under14&competitionType=competition_1'),
  sa('read: Super Admin', 'GET', `/api/superadmin/lots${q('gender=Male&ageGroup=Under14&competitionType=competition_1')}`),
  jo('read: a judge', 'GET', `/api/judge/lots${q('gender=Male&ageGroup=Under14&competitionType=competition_1')}`),
  nia('read: an evaluation judge may read', 'GET', `/api/judge/lots${q('gender=Male&ageGroup=Under14&competitionType=competition_2')}`),
  // ---- the draw
  ad('draw: includePlayers not a boolean', 'POST', `/api/admin/lots/draw${q()}`, { ...GIRLS, includePlayers: 'maybe' }),
  ad('draw: no submitted team', 'POST', `/api/admin/lots/draw${q()}`, cat('Male', 'Under10', 'competition_1')),
  ad('draw: a final whose one entry has no athlete', 'POST', `/api/admin/lots/draw${q()}`, cat('Male', 'Under16', 'competition_2')),
  ad('draw: one team, one athlete (a new order)', 'POST', `/api/admin/lots/draw${q()}`, GIRLS),
  ad('draw: teams only, the athletes kept', 'POST', `/api/admin/lots/draw${q()}`, { ...GIRLS, includePlayers: false }),
  ad('draw: a final, its one finalist', 'POST', `/api/admin/lots/draw${q()}`, { ...GIRLS_FINAL, competitionType: 'Competition II' }),
  sa('draw: Super Admin, the meet in the body', 'POST', '/api/superadmin/lots/draw', { ...GIRLS, competitionId: COMP, includePlayers: 'true' }),
  // ---- the team order
  ad('teams: no list', 'PUT', `/api/admin/lots/teams${q()}`, BOYS),
  ad('teams: an empty list', 'PUT', `/api/admin/lots/teams${q()}`, { ...BOYS, teamIds: [] }),
  ad('teams: a bad id', 'PUT', `/api/admin/lots/teams${q()}`, { ...BOYS, teamIds: ['nope'] }),
  ad('teams: a final has no team order', 'PUT', `/api/admin/lots/teams${q()}`, { ...BOYS_FINAL, teamIds: [T(1)] }),
  ad('teams: a team not in the category', 'PUT', `/api/admin/lots/teams${q()}`, { ...BOYS, teamIds: [T(1), T(4)] }),
  ad('teams: a team twice', 'PUT', `/api/admin/lots/teams${q()}`, { ...BOYS, teamIds: [T(1), T(1)] }),
  ad('teams: Tigers first, the rest after, lots kept', 'PUT', `/api/admin/lots/teams${q()}`, { ...BOYS, teamIds: [T(1)] }),
  ad('teams: a category with no order yet', 'PUT', `/api/admin/lots/teams${q()}`, { ...cat('Male', 'Under16', 'competition_1'), teamIds: [T(3)] }),
  ad('players: a hand-set athlete order, no lot', 'PUT', `/api/admin/lots/players${q()}`, { ...cat('Male', 'Under16', 'competition_1'), teamId: T(3), playerIds: [GONE] }),
  ad('draw: teams only, the hand-set athlete order kept', 'POST', `/api/admin/lots/draw${q()}`, { ...cat('Male', 'Under16', 'competition_1'), includePlayers: false }),
  ad('draw: includePlayers "false" (a string) draws the athletes too', 'POST', `/api/admin/lots/draw${q()}`, { ...cat('Male', 'Under16', 'competition_1'), includePlayers: 'false' }),
  // ---- the athlete order
  ad('players: no team', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS, playerIds: [P(1)] }),
  ad('players: a bad team id', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS, teamId: 'bad', playerIds: [P(1)] }),
  ad('players: a team not in the category', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS, teamId: T(3), playerIds: [P(6)] }),
  ad('players: an athlete not on the team', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS, teamId: T(1), playerIds: [P(5)] }),
  ad('players: an athlete twice', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS, teamId: T(1), playerIds: [P(2), P(2)] }),
  ad('players: Dev first, lots kept', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS, teamId: T(1), playerIds: [P(4)] }),
  ad('players: a second team\'s order added', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS, teamId: T(2), playerIds: [P(5)] }),
  ad('players: a final, the whole order', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS_FINAL, playerIds: [P(4)] }),
  ad('players: not a finalist', 'PUT', `/api/admin/lots/players${q()}`, { ...BOYS_FINAL, playerIds: [P(1)] }),
  // ---- the panel
  del('judge: no sequencing seat in the token\'s meet', 'PUT', '/api/judge/lots/teams', { ...BOYS, competitionId: COMP, teamIds: [T(2)] }),
  nia('judge: switches to the meet', 'PUT', `/api/judge/competition/${COMP}/set`),
  nia('judge: an evaluation judge of this panel (a Scorer elsewhere) may not reorder', 'PUT', '/api/judge/lots/teams', { ...BOYS, competitionId: COMP, teamIds: [T(2)] }),
  jo('judge: a Senior Judge of another meet', 'PUT', '/api/judge/lots/teams', { ...BOYS, competitionId: COMP, teamIds: [T(2)] }),
  jo('judge: switches to the meet', 'PUT', `/api/judge/competition/${COMP}/set`),
  jo('judge: a Senior Judge of another category', 'PUT', '/api/judge/lots/teams', { ...GIRLS, competitionId: COMP, teamIds: [T(3)] }),
  jo('judge: a Senior Judge of the other gender', 'PUT', '/api/judge/lots/teams', { ...BOYS, gender: 'Female', competitionId: COMP, teamIds: [T(2)] }),
  jo('judge: a Senior Judge of another age group', 'PUT', '/api/judge/lots/teams', { ...BOYS, ageGroup: 'Under12', competitionId: COMP, teamIds: [T(2)] }),
  jo('judge: a seat for another competition', 'PUT', '/api/judge/lots/players', { ...BOYS, competitionType: 'competition_2', competitionId: COMP, playerIds: [P(5)] }),
  jo('judge: the Senior Judge reorders the teams, the meet from the token', 'PUT', '/api/judge/lots/teams', { ...BOYS, teamIds: [T(2)] }),
  jo('judge: the Senior Judge reorders an athlete', 'PUT', '/api/judge/lots/players', { ...BOYS, competitionId: COMP, teamId: T(1), playerIds: [P(1)] }),
  del('judge: switches to the meet', 'PUT', `/api/judge/competition/${COMP}/set`),
  del('judge: a Scorer with no types covers a final', 'PUT', '/api/judge/lots/players', { ...GIRLS_FINAL, competitionId: COMP, playerIds: [P(6)] }),
  del('judge: switches to the closed meet', 'PUT', `/api/judge/competition/${COMP_L}/set`),
  del('judge: a closed meet', 'PUT', '/api/judge/lots/teams', { ...GIRLS, competitionId: COMP_L, teamIds: [T(3)] }),
  // ---- the guards
  ad('admin: another meet', 'GET', `/api/admin/lots?competitionId=${COMP_A}&gender=Male&ageGroup=Under14&competitionType=competition_1`),
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  { name: 'coach: refused', actor: 'coach', method: 'GET', path: `/api/admin/lots${q('gender=Male&ageGroup=Under14&competitionType=competition_1')}`, userType: 'coach' },
];

recordSteps({
  label: 'lots',
  script: 'lots.js',
  out: OUT,
  mongoPort: 27200,
  nodePort: 5173,
  db: 'twin_test_lots_e2e',
  collections: ['performanceorders'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
  // an upsert's base document takes these in an order mongod does not fix
  unorderedFields: { performanceorders: ['competition', 'gender', 'ageGroup', 'competitionType'] },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
