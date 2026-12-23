#!/usr/bin/env node
'use strict';
/**
 * Invited coaches oracle (sync decb4c0): Node's real server in production (contract/login.js's settings) answering
 * GET and PUT /api/admin/invited-coaches and /api/superadmin/invited-coaches: the invite list with every active coach
 * (and their team names), the replacement (ids that are no coach dropped, duplicates folded), the refusals (role,
 * validator, the meet's scope, a locked meet): contract/invitedcoaches.json.
 *
 *   node contract/invitedcoaches.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'invitedcoaches.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const cid = (n) => `64a0000000000000000000c${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.admins[0] = { ...s.admins[0], competitions: [L.oid(mid(1)), L.oid(mid(2)), L.oid(mid(3)), L.oid(mid(5))] };
  const meet = (n, name, level, startIn, endIn, extra = {}) => ({
    _id: L.oid(mid(n)), name, level, place: 'Pune', year: 2026, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + endIn),
    status: 'upcoming', admins: [L.oid('64a0000000000000000000a1')], ageGroups: [], customAgeGroups: [], registeredTeams: [], playerFee: 500,
    isDeleted: false, ...at(n * 1000), ...extra,
  });
  const entry = (team, coach) => ({ team: L.oid(tid(team)), coach: L.oid(cid(coach)), players: [], isActive: true });
  s.competitions = [
    meet(1, 'State Meet', 'state', 3 * DAY, 4 * DAY, { invitedCoaches: [L.oid(cid(1)), L.oid(cid(4))], registeredTeams: [entry(2, 3)] }),
    meet(2, 'District Meet', 'district', 3 * DAY, 4 * DAY),
    meet(3, 'Old National', 'national', -10 * DAY, -9 * DAY, { status: 'completed' }),
    meet(4, 'Not Hers', 'international', 3 * DAY, 4 * DAY),
    meet(5, 'Gone Meet', 'state', 3 * DAY, 4 * DAY, { isDeleted: true }),
  ];
  const coach = (n, first, last, extra = {}) => ({ _id: L.oid(cid(n)), firstName: first, lastName: last, email: `${first.toLowerCase()}${n}@x.test`, phone: '9000000002',
    password: L.hash('Coach-Pass-1'), isActive: true, ...at(DAY), ...extra });
  s.coaches = [
    ...s.coaches,
    coach(2, 'Bea', 'Bell'),
    coach(3, 'Al', 'Ant'),
    coach(4, 'Zed', undefined),
    coach(5, 'Ina', 'Idle', { isActive: false }),
    { ...coach(6, 'No', 'Name'), firstName: undefined, lastName: undefined },
  ];
  s.teams = [
    { _id: L.oid(tid(1)), name: 'Tigers', coach: L.oid(cid(1)), coCoaches: [], isActive: true, ...at(3 * DAY) },
    { _id: L.oid(tid(2)), name: 'Lions', coach: L.oid(cid(3)), coCoaches: [], isActive: true, ...at(2 * DAY) },
    { _id: L.oid(tid(3)), name: 'Cubs', coach: L.oid(cid(1)), coCoaches: [], isActive: true, ...at(DAY) },
  ];
  return s;
}

const ad = (name, method, p, body) => ({ name, actor: 'admin', method, path: p, userType: 'admin', ...(body !== undefined ? { body } : {}) });
const su = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const A = '/api/admin/invited-coaches';
const S = '/api/superadmin/invited-coaches';
const q = (n) => `?competitionId=${mid(n)}`;

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  ad('admin: the invite list', 'GET', `${A}${q(1)}`),
  ad('admin: a district meet', 'GET', `${A}${q(2)}`),
  ad('admin: no competition', 'GET', A),
  ad('admin: a meet not hers', 'GET', `${A}${q(4)}`),
  ad('admin: a deleted meet', 'GET', `${A}${q(5)}`),
  ad('admin: an id that is not one', 'GET', `${A}?competitionId=nope`),
  { name: 'coach: refused', actor: 'coach', method: 'GET', path: `${A}${q(1)}`, userType: 'coach' },
  { name: 'signed out: refused', actor: 'anon', method: 'GET', path: `${A}${q(1)}` },
  su('super: the invite list', 'GET', `${S}${q(1)}`),
  su('super: a meet not hers', 'GET', `${S}${q(4)}`),
  su('super: no competition', 'GET', S),
  su('super: an id that is not one', 'GET', `${S}?competitionId=nope`),
  su('super: an unknown meet', 'GET', `${S}?competitionId=64e00000000000000000e0ff`),
  su('super: a deleted meet', 'GET', `${S}${q(5)}`),
  ad('admin: save (duplicates folded, non-coach dropped)', 'PUT', `${A}${q(1)}`, { coachIds: [cid(2), cid(3), cid(2), cid(9)] }),
  ad('admin: the list after', 'GET', `${A}${q(1)}`),
  ad('admin: save in the body', 'PUT', A, { competitionId: mid(2), coachIds: [cid(1), cid(5)] }),
  ad('admin: clear the list', 'PUT', `${A}${q(1)}`, { coachIds: [] }),
  ad('admin: coachIds missing', 'PUT', `${A}${q(1)}`, {}),
  ad('admin: coachIds not a list', 'PUT', `${A}${q(1)}`, { coachIds: cid(1) }),
  ad('admin: a bad id', 'PUT', `${A}${q(1)}`, { coachIds: [cid(1), 'x', 7] }),
  ad('admin: more than 5000', 'PUT', `${A}${q(1)}`, { coachIds: Array.from({ length: 5001 }, () => cid(1)) }),
  ad('admin: a finished meet is locked', 'PUT', `${A}${q(3)}`, { coachIds: [cid(1)] }),
  ad('admin: a meet not hers', 'PUT', `${A}${q(4)}`, { coachIds: [cid(1)] }),
  ad('admin: no competition', 'PUT', A, { coachIds: [cid(1)] }),
  { name: 'coach: save refused', actor: 'coach', method: 'PUT', path: `${A}${q(1)}`, userType: 'coach', body: { coachIds: [cid(1)] } },
  su('super: save', 'PUT', S, { competitionId: mid(4), coachIds: [cid(3), cid(4)] }),
  su('super: the list after', 'GET', `${S}${q(4)}`),
  su('super: save in a finished meet', 'PUT', S, { competitionId: mid(3), coachIds: [cid(3)] }),
  su('super: no competition', 'PUT', S, { coachIds: [cid(3)] }),
  su('super: a bad competition id', 'PUT', S, { competitionId: 'x', coachIds: [cid(3)] }),
  su('super: both rules fail', 'PUT', S, { competitionId: 'x', coachIds: ['y'] }),
  su('super: an unknown meet', 'PUT', S, { competitionId: '64e00000000000000000e0ff', coachIds: [cid(3)] }),
  su('super: a deleted meet', 'PUT', S, { competitionId: mid(5), coachIds: [cid(3)] }),
];

recordSteps({
  label: 'invitedcoaches',
  script: 'invitedcoaches.js',
  out: OUT,
  mongoPort: 27219,
  nodePort: 5192,
  db: 'twin_test_invitedcoaches_e2e',
  collections: ['competitions'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
