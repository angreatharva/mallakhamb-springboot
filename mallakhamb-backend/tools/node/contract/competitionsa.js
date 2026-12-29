#!/usr/bin/env node
'use strict';
/**
 * Super Admin competition oracle (Stage 4 wave 4a, competition C2): Node's real server in production (contract/login.js's
 * settings) answering /api/superadmin/competitions (list, create, get, update, delete, admins), the deleted list and
 * restore, and /api/competitions/:id/admins: contract/competitionsa.json.
 *
 * The Super Admin's create and update have no request validator: the service checks the fee, the fee window, the team
 * size, the apparatus and the age groups, Mongoose the rest; update writes whatever else the body holds.
 *
 *   node contract/competitionsa.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'competitionsa.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const aid = (n) => `64a0000000000000000000a${n}`;
const S = '/api/superadmin/competitions';
const DAY = 864e5;
const iso = (ms) => new Date(L.NOW + ms).toISOString();

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.admins[0] = { ...s.admins[0], competitions: [L.oid(mid(1))] };
  s.admins.push({ _id: L.oid(aid(6)), name: 'Bea Admin', email: 'bea@x.test', password: L.hash('Admin-Pass-4'), role: 'admin', isActive: true, competitions: [], ...at(DAY) });
  const meet = (n, name, startIn, endIn, status, extra = {}) => ({
    _id: L.oid(mid(n)), name, level: 'district', place: 'Pune', year: 2026, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + endIn),
    status, competitionTypes: ['competition_1'], admins: [L.oid(aid(1))], ageGroups: [], customAgeGroups: [], registeredTeams: [],
    playerFee: 500, isDeleted: false, ...at(n * 1000), ...extra,
  });
  s.competitions = [
    meet(1, 'Pune Open', 10 * DAY, 11 * DAY, 'upcoming', {
      competitionTypes: ['competition_1', 'competition_2'],
      customAgeGroups: [{ key: 'CustomVeterans', label: 'Veterans', minAge: 35, maxAge: null }],
      ageGroups: [{ gender: 'Male', ageGroup: 'CustomVeterans' }],
      registeredTeams: [{ team: L.oid('64f0000000000000000000f1'), coach: L.oid('64a0000000000000000000c1'), players: [{ player: L.oid('64a0000000000000000000d1'), gender: 'Male', ageGroup: 'CustomVeterans' }], isSubmitted: true }],
    }),
    meet(2, 'Started Meet', -DAY, DAY, 'ongoing', { registeredTeams: [{ team: L.oid('64f0000000000000000000f1'), players: [] }] }),
    // an admin listed twice: removing another keeps both, as Node's filter does
    meet(3, 'Done Meet', -10 * DAY, -9 * DAY, 'completed', { admins: [L.oid(aid(1)), L.oid(aid(2)), L.oid(aid(2))] }),
    meet(4, 'Deleted Meet', 5 * DAY, 6 * DAY, 'upcoming', { isDeleted: true, ...at(3 * DAY) }),
    meet(5, 'Gone Meet', 5 * DAY, 6 * DAY, 'upcoming', { isDeleted: true, ...at(2 * DAY) }),
    meet(6, 'Fee Meet', 20 * DAY, 21 * DAY, 'upcoming', { registrationOpenDate: L.date(L.NOW + DAY), feeDueDate: L.date(L.NOW + 10 * DAY), lateFee: 100 }),
  ];
  return s;
}

const st = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const base = {
  name: 'Nashik Open', level: 'district', place: 'Nashik', year: '2027', startDate: iso(20 * DAY), endDate: iso(21 * DAY),
  competitionTypes: ['competition_1'], playerFee: 500, maxTeamSize: 6,
};
const R = 'A correction';

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  // ---- list and get
  st('list: live meets, newest first', 'GET', S),
  st('get: one', 'GET', `${S}/${mid(1)}`),
  st('get: no such meet (null)', 'GET', `${S}/64e00000000000000000e0ff`),
  st('get: a deleted meet (null)', 'GET', `${S}/${mid(4)}`),
  st('get: not an id', 'GET', `${S}/nope`),
  { name: 'admin: the list refused', actor: 'admin', method: 'GET', path: S, userType: 'admin' },
  // ---- create: the service's checks
  st('create: no fee', 'POST', S, { ...base, playerFee: undefined }),
  st('create: a negative fee', 'POST', S, { ...base, playerFee: '-5' }),
  st('create: a fee that is not a number', 'POST', S, { ...base, playerFee: 'abc' }),
  st('create: no team size', 'POST', S, { ...base, maxTeamSize: undefined }),
  st('create: a team size of 5', 'POST', S, { ...base, maxTeamSize: '5' }),
  st('create: an opening date that is not one', 'POST', S, { ...base, registrationOpenDate: 'soon' }),
  st('create: opens after the fee deadline', 'POST', S, { ...base, registrationOpenDate: iso(8 * DAY), feeDueDate: iso(5 * DAY) }),
  st('create: opens on the start', 'POST', S, { ...base, registrationOpenDate: iso(20 * DAY) }),
  st('create: fees due on the start', 'POST', S, { ...base, feeDueDate: iso(20 * DAY) }),
  st('create: a late fee with no deadline', 'POST', S, { ...base, lateFee: 100 }),
  st('create: a negative late fee', 'POST', S, { ...base, lateFee: -1, feeDueDate: iso(5 * DAY) }),
  st('create: hanging for women', 'POST', S, { ...base, apparatusByGender: { competition_1: { Female: ['Hanging Mallakhamb'] } } }),
  st('create: two custom groups with one name', 'POST', S, { ...base, customAgeGroups: [{ label: 'Vets' }, { label: ' vets ' }] }),
  st('create: a custom group named like a COP one', 'POST', S, { ...base, customAgeGroups: [{ label: 'Under 12' }], ageGroups: [{ gender: 'Female', ageGroup: 'CustomUnder12' }] }),
  st('create: an unknown level (Mongoose)', 'POST', S, { ...base, level: 'galactic' }),
  st('create: two unknown types and no level (Mongoose, by element)', 'POST', S, { ...base, competitionTypes: ['competition_9', 'competition_1', 'x'], level: undefined }),
  st('create: ends before it starts (Mongoose)', 'POST', S, { ...base, endDate: iso(19 * DAY) }),
  // ---- create
  st('create', 'POST', S, {
    ...base, name: '  Nashik  <b>Open</b> ', description: ' A <i>meet</i> ', playerFee: '400', maxTeamSize: '4', status: 'ongoing',
    registrationOpenDate: iso(DAY), feeDueDate: iso(5 * DAY), lateFee: '150', admins: [aid(1), aid(6)],
    apparatusByGender: { competition_1: { Male: ['Rope Mallakhamb', 'Pole Mallakhamb'], Female: ['Rope Mallakhamb'] } },
    customAgeGroups: [{ label: 'Masters', minAge: '40' }, { label: 'Kids', maxAge: 8, key: 'CustomTiny' }],
    ageGroups: [{ gender: 'Male', ageGroup: 'CustomMasters' }, { gender: 'Female', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'CustomMasters' }],
    apparatusFees: { competition_1: '250' }, foo: 'bar',
  }),
  st('create: its creator as its admin', 'POST', S, { ...base, name: 'Solo Meet', lateFee: '', feeDueDate: '' }),
  st('create: the same name, year and place', 'POST', S, { ...base, name: 'Solo Meet' }),
  st('list: after', 'GET', S),
  // ---- update
  st('update: no such meet', 'PUT', `${S}/64e00000000000000000e0ff`, { name: 'X Meet' }),
  st('update: a deleted meet', 'PUT', `${S}/${mid(4)}`, { name: 'X Meet' }),
  st('update: not an id', 'PUT', `${S}/nope`, { name: 'X Meet' }),
  st('update: the deadline cleared, the late fee left', 'PUT', `${S}/${mid(6)}`, { feeDueDate: '' }),
  st('update: the deadline and the late fee cleared', 'PUT', `${S}/${mid(6)}`, { feeDueDate: '', lateFee: '', reason: R }),
  st('update: a team size of 5', 'PUT', `${S}/${mid(1)}`, { maxTeamSize: 5 }),
  st('update: a fee that is not a number', 'PUT', `${S}/${mid(1)}`, { playerFee: 'x' }),
  st('update: a group still entered removed', 'PUT', `${S}/${mid(1)}`, { customAgeGroups: [] }),
  st('update: groups, fee and size', 'PUT', `${S}/${mid(1)}`, {
    name: ' Pune  Open 2 ', playerFee: '600', maxTeamSize: 6, reason: '  Season two  ',
    customAgeGroups: [{ key: 'CustomVeterans', label: 'Veterans', minAge: 35 }, { label: 'Masters', minAge: 40 }],
    ageGroups: [{ gender: 'Male', ageGroup: 'CustomVeterans' }, { gender: 'Male', ageGroup: 'CustomMasters' }],
    apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb'] }, competition_2: { Female: ['Rope Mallakhamb'] } },
  }),
  st('update: an unknown type', 'PUT', `${S}/${mid(2)}`, { competitionTypes: ['competition_9'] }),
  st('update: the status, unchecked', 'PUT', `${S}/${mid(1)}`, { status: 'completed' }),
  st('update: the entries overwritten', 'PUT', `${S}/${mid(2)}`, { registeredTeams: [], description: 'Reset' }),
  // ---- delete and restore
  st('delete: a running meet', 'DELETE', `${S}/${mid(2)}`),
  st('delete: not an id', 'DELETE', `${S}/nope`),
  st('delete', 'DELETE', `${S}/${mid(6)}`),
  st('delete: again', 'DELETE', `${S}/${mid(6)}`),
  st('deleted: the list', 'GET', '/api/superadmin/competitions-deleted'),
  st('restore: not an id', 'POST', `${S}/nope/restore`, { reason: R }),
  st('restore: no reason', 'POST', `${S}/${mid(4)}/restore`, {}),
  st('restore: a live meet', 'POST', `${S}/${mid(1)}/restore`, { reason: R }),
  st('restore', 'POST', `${S}/${mid(4)}/restore`, { reason: '  Deleted by mistake ' }),
  st('deleted: the list after', 'GET', '/api/superadmin/competitions-deleted'),
  // ---- admins, the Super Admin's routes
  st('admins: remove one not listed (the twice-listed one stays twice)', 'DELETE', `${S}/${mid(3)}/admins/${aid(6)}`),
  st('admins: assign', 'POST', `${S}/${mid(3)}/admins`, { adminId: aid(6) }),
  st('admins: assign again', 'POST', `${S}/${mid(3)}/admins`, { adminId: aid(6) }),
  st('admins: no such admin', 'POST', `${S}/${mid(3)}/admins`, { adminId: '64a00000000000000000a0ff' }),
  st('admins: no such meet', 'POST', `${S}/64e00000000000000000e0ff/admins`, { adminId: aid(6) }),
  st('admins: remove', 'DELETE', `${S}/${mid(3)}/admins/${aid(1)}`),
  st('admins: remove one with no account', 'DELETE', `${S}/${mid(3)}/admins/64a00000000000000000a0ff`),
  // ---- admins, /api/competitions/:id/admins
  st('competition: read (cached)', 'GET', `/api/competitions/${mid(2)}`),
  st('competition admins: assign', 'POST', `/api/competitions/${mid(2)}/admins`, { adminId: aid(6) }),
  st('competition: read again (the cache was cleared)', 'GET', `/api/competitions/${mid(2)}`),
  st('competition admins: no such admin', 'POST', `/api/competitions/${mid(2)}/admins`, { adminId: '64a00000000000000000a0ff' }),
  st('competition admins: no such meet', 'POST', '/api/competitions/64e00000000000000000e0ff/admins', { adminId: aid(6) }),
  st('competition admins: remove', 'DELETE', `/api/competitions/${mid(2)}/admins/${aid(1)}`),
  { name: 'admin: assigning refused', actor: 'admin', method: 'POST', path: `/api/competitions/${mid(2)}/admins`, userType: 'admin', body: { adminId: aid(6) } },
  st('list: at the end', 'GET', S),
];

recordSteps({
  label: 'competitionsa',
  script: 'competitionsa.js',
  out: OUT,
  mongoPort: 27156,
  nodePort: 5134,
  db: 'twin_test_competitionsa_e2e',
  collections: ['competitions', 'admins', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
