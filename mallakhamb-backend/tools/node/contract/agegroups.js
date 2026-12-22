#!/usr/bin/env node
'use strict';
/**
 * Age groups and dashboards oracle (Stage 4 wave 4a, competition C3): Node's real server in production
 * (contract/login.js's settings) answering /api/admin/age-groups (start, end, status), /api/superadmin's two age-group
 * starts, /api/admin/dashboard[/stats], /api/admin/system/health, /api/superadmin/stats and /dashboard:
 * contract/agegroups.json.
 *
 * Ending an age group finds it by a `name` the age-group rows do not have, so a real one always answers 404 (F47); the
 * Super Admin's start has no competition context, so it acts on whichever live meet Mongoose finds first.
 *
 *   node contract/agegroups.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps, watcher } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'agegroups.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const pid = (n) => `64a00000000000000000dd0${n}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.admins[0] = { ...s.admins[0], competitions: [L.oid(mid(1)), L.oid(mid(2)), L.oid(mid(3)), L.oid(mid(5))] };
  const meet = (n, name, startIn, endIn, extra = {}) => ({
    _id: L.oid(mid(n)), name, level: 'district', place: 'Pune', year: 2026, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + endIn),
    status: 'upcoming', competitionTypes: ['competition_1', 'competition_2'], admins: [L.oid('64a0000000000000000000a1')],
    ageGroups: [], customAgeGroups: [], startedAgeGroups: [], registeredTeams: [], playerFee: 500, isDeleted: false, ...at(n * 1000), ...extra,
  });
  const entry = (team, players, extra = {}) => ({ team: L.oid(`64f0000000000000000000f${team}`), coach: L.oid('64a0000000000000000000c1'), players, isSubmitted: false, ...extra });
  const p = (n, gender, ageGroup) => ({ player: L.oid(pid(n)), ...(gender ? { gender } : {}), ...(ageGroup ? { ageGroup } : {}) });
  s.competitions = [
    meet(1, 'Pune Open', 3 * DAY, 4 * DAY, {
      ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'CustomVeterans' }],
      customAgeGroups: [{ key: 'CustomVeterans', label: 'Veterans', minAge: 35, maxAge: null }],
      startedAgeGroups: [{ gender: 'Female', ageGroup: 'Under12', competitionType: 'competition_2', startedAt: L.date(L.NOW - DAY) }],
      registeredTeams: [
        entry(1, [p(1, 'Male', 'Under14'), p(2, 'Female', 'Under12'), p(3)], { isActive: true, isSubmitted: true }),
        entry(2, [p(4, 'Male', 'Under14')], { isActive: false }),
        entry(3, [p(5, 'Female', 'Under12')]),
      ],
    }),
    meet(2, 'Gone Meet', 3 * DAY, 4 * DAY, { isDeleted: true }),
    meet(3, 'Old Meet', -10 * DAY, -9 * DAY, { ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }] }),
    meet(4, 'Not Hers', 3 * DAY, 4 * DAY),
    meet(5, 'Legacy Meet', 5 * DAY, 6 * DAY, {
      // a row from before the schema: a `name`, which is what endAgeGroup looks for
      ageGroups: [{ gender: 'Male', ageGroup: 'Under14', name: 'Under14' }],
      allAgesFinals: true,
      registeredTeams: [entry(1, [p(1)], { isActive: true }), entry(4, [p(6, 'Female'), p(9, 'Male')], { isActive: true }) /* p9 has no account */],
    }),
  ];
  s.players = [
    ...s.players,
    ...[1, 2, 3, 4, 5, 6].map((n) => ({ _id: L.oid(pid(n)), firstName: `P${n}`, lastName: 'Kid', loginId: `p${n}.kid.010110`, emailType: 'self', email: `p${n}@kid.io`,
      password: L.hash(`Player-Pass-${n}`), gender: n % 2 ? 'Male' : 'Female', ageGroup: 'Under14', isActive: true, ...at(DAY) })),
  ];
  s.judgeassignments = [
    ...s.judgeassignments,
    { _id: L.oid('64e0000000000000000000a1'), judgeAccount: L.oid('64a0000000000000000000b1'), competition: L.oid(mid(1)), gender: 'Male', ageGroup: 'Under14', judgeNo: 1, judgeType: 'Judge 1', isActive: true, ...at(DAY) },
    { _id: L.oid('64e0000000000000000000a2'), judgeAccount: L.oid('64a0000000000000000000b2'), competition: L.oid(mid(1)), gender: 'Male', ageGroup: 'Under14', judgeNo: 2, judgeType: 'Judge 2', isActive: false, ...at(DAY) },
  ];
  return s;
}

const ad = (name, method, p, body) => ({ name, actor: 'admin', method, path: p, userType: 'admin', ...(body !== undefined ? { body } : {}) });
const su = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const A = '/api/admin';
const q = (n) => `competitionId=${mid(n)}`;
const start = (n, gender, ageGroup, competitionType) => ({ competitionId: mid(n), gender, ageGroup, competitionType });

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // a super admin's socket that watches the competition rooms (Stage 5)
  ...watcher('super', 'watch', [], [1, 2, 3, 4, 5].map(mid)),
  // ---- admin dashboard
  ad('dashboard', 'GET', `${A}/dashboard?${q(1)}`),
  ad('dashboard: stats', 'GET', `${A}/dashboard/stats?${q(1)}`),
  ad('dashboard: no competition', 'GET', `${A}/dashboard`),
  ad('dashboard: a meet not hers', 'GET', `${A}/dashboard?${q(4)}`),
  ad('dashboard: a deleted meet', 'GET', `${A}/dashboard?${q(2)}`),
  su('dashboard: the super admin, any meet', 'GET', `${A}/dashboard/stats?${q(4)}`),
  { name: 'coach: dashboard refused', actor: 'coach', method: 'GET', path: `${A}/dashboard?${q(1)}`, userType: 'coach' },
  { ...ad('system health', 'GET', `${A}/system/health`), maskNumbers: ['uptime', 'used', 'total'] },
  // ---- age groups
  ad('age groups: status', 'GET', `${A}/age-groups/status?${q(1)}`),
  ad('age groups: status, a deleted meet', 'GET', `${A}/age-groups/status?${q(2)}`),
  ad('start: nothing', 'POST', `${A}/age-groups/start`, { competitionId: mid(1) }),
  ad('start: bad values', 'POST', `${A}/age-groups/start`, start(1, 'X', 'Under99', 'competition_9')),
  ad('start: a group the meet does not run', 'POST', `${A}/age-groups/start`, start(1, 'Male', 'Under18', 'competition_1')),
  ad('start: All ages outside Competition II', 'POST', `${A}/age-groups/start`, start(5, 'Male', 'AllAges', 'competition_1')),
  ad('start: All ages where the meet has no all-ages finals', 'POST', `${A}/age-groups/start`, start(1, 'Male', 'AllAges', 'competition_2')),
  ad('start', 'POST', `${A}/age-groups/start`, { ...start(1, ' Male ', 'Under14', 'competition_1') }),
  ad('start: again', 'POST', `${A}/age-groups/start`, start(1, 'Male', 'Under14', 'competition_1')),
  ad('start: another type', 'POST', `${A}/age-groups/start`, start(1, 'Male', 'Under14', 'competition_2')),
  ad('start: a custom group', 'POST', `${A}/age-groups/start`, start(1, 'Male', 'CustomVeterans', 'competition_1')),
  ad('start: All ages in Competition II', 'POST', `${A}/age-groups/start`, start(5, 'Female', 'AllAges', 'competition_2')),
  ad('start: a finished meet is locked', 'POST', `${A}/age-groups/start`, start(3, 'Male', 'Under14', 'competition_1')),
  ad('start: a deleted meet', 'POST', `${A}/age-groups/start`, start(2, 'Male', 'Under14', 'competition_1')),
  ad('end: not an age group', 'POST', `${A}/age-groups/Under99/end`, { competitionId: mid(1) }),
  ad('end: a real one (no name on the row: 404)', 'POST', `${A}/age-groups/Under14/end`, { competitionId: mid(1) }),
  ad('end: a deleted meet', 'POST', `${A}/age-groups/Under14/end`, { competitionId: mid(2) }),
  su('start: the super admin (no competition: the first live meet)', 'POST', '/api/superadmin/age-groups/start', { gender: 'Female', ageGroup: 'Under12', competitionType: 'competition_1' }),
  su('start: the alias, again', 'POST', '/api/superadmin/competition/age-group/start', { gender: 'Female', ageGroup: 'Under12', competitionType: 'competition_1' }),
  su('start: the super admin, no validator', 'POST', '/api/superadmin/age-groups/start', { gender: 'X' }),
  { name: 'coach: start refused', actor: 'coach', method: 'POST', path: `${A}/age-groups/start`, userType: 'coach', body: start(1, 'Male', 'Under14', 'competition_3') },
  ad('age groups: status after', 'GET', `${A}/age-groups/status?${q(1)}`),
  // ---- super admin
  su('stats', 'GET', '/api/superadmin/stats'),
  su('super dashboard: every meet', 'GET', '/api/superadmin/dashboard'),
  su('super dashboard: one meet', 'GET', `/api/superadmin/dashboard?${q(5)}`),
  su('super dashboard: an empty competitionId is every meet', 'GET', '/api/superadmin/dashboard?competitionId='),
  su('super dashboard: a deleted meet', 'GET', `/api/superadmin/dashboard?${q(2)}`),
  su('super dashboard: no such meet', 'GET', '/api/superadmin/dashboard?competitionId=64e00000000000000000e0ff'),
  su('super dashboard: not an id', 'GET', '/api/superadmin/dashboard?competitionId=nope'),
  { name: 'admin: stats refused', actor: 'admin', method: 'GET', path: '/api/superadmin/stats', userType: 'admin' },
];

recordSteps({
  label: 'agegroups',
  script: 'agegroups.js',
  out: OUT,
  mongoPort: 27158,
  nodePort: 5135,
  db: 'twin_test_agegroups_e2e',
  collections: ['competitions'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
