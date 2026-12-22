#!/usr/bin/env node
'use strict';
/**
 * Competition writes oracle (Stage 4 wave 4a, competition C1b): Node's real server in production (contract/login.js's
 * settings) answering POST /api/competitions, PUT and DELETE /api/competitions/:id and PATCH /:id/status:
 * contract/competitionwrites.json.
 *
 * Create and update run the validator (escape, toInt, toDate), sanitizeCompetitionData, drop the Super Admin's fee
 * fields (customAgeGroups included), derive apparatusConfig from apparatusByGender and check the age groups against
 * the meet's own; status changes follow the dates; delete refuses a started meet and unlinks its admins.
 *
 *   node contract/competitionwrites.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps, watcher } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'competitionwrites.json');
const mid = (n) => `64e0000000000000000000e${n}`;
const C = '/api/competitions';
const DAY = 864e5;
const iso = (ms) => new Date(L.NOW + ms).toISOString();

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.admins[0] = { ...s.admins[0], competitions: [L.oid(mid(1)), L.oid(mid(5))] };
  const meet = (n, name, startIn, endIn, status, extra = {}) => ({
    _id: L.oid(mid(n)), name, level: 'district', place: 'Pune', year: 2026, startDate: L.date(L.NOW + startIn), endDate: L.date(L.NOW + endIn),
    status, competitionTypes: ['competition_1'], admins: [L.oid('64a0000000000000000000a1')], ageGroups: [], customAgeGroups: [],
    registeredTeams: [], isDeleted: false, ...at(n * 1000), ...extra,
  });
  s.competitions = [
    meet(1, 'Pune Open', 3 * DAY, 4 * DAY, 'upcoming', {
      competitionTypes: ['competition_1', 'competition_2'],
      customAgeGroups: [
        { key: 'CustomVeterans', label: 'Veterans', minAge: 35, maxAge: null },
        { key: 'CustomUnder10', label: 'Under 10', minAge: null, maxAge: 10 },
      ],
      ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }],
      lateFee: 100,
    }),
    meet(2, 'Started Meet', -DAY, DAY, 'ongoing'),
    meet(3, 'Done Meet', -10 * DAY, -9 * DAY, 'completed'),
    meet(4, 'Deleted Meet', 5 * DAY, 6 * DAY, 'upcoming', { isDeleted: true }),
    meet(5, 'Future Meet', 10 * DAY, 11 * DAY, 'upcoming'),
    meet(6, 'Ends Now', -DAY, 0, 'ongoing'), // completed is refused until after the end, the end itself included
  ];
  return s;
}

const st = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const base = {
  name: 'Nashik  <b>Open</b>', level: 'district', competitionTypes: ['competition_1'], place: '  New   Nashik ', year: '2027',
  startDate: iso(5 * DAY), endDate: iso(6 * DAY),
};

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'coach@x.test', password: 'Coach-Pass-1' } },
  // a super admin's socket that watches the competition broadcasts (Stage 5)
  ...watcher('super', 'watch', [], [1, 2, 3, 4, 5].map(mid)),
  st('list: before', 'GET', `${C}?limit=3`),
  // ---- create: the validator
  st('create: nothing', 'POST', C, {}),
  st('create: an unknown type', 'POST', C, { ...base, competitionTypes: ['competition_9'] }),
  st('create: no types', 'POST', C, { ...base, competitionTypes: [] }),
  st('create: an empty apparatus list', 'POST', C, { ...base, apparatusConfig: { competition_1: [] } }),
  st('create: an unknown apparatus key', 'POST', C, { ...base, apparatusConfig: { competition_4: ['Pole Mallakhamb'] } }),
  st('create: a team size of 5', 'POST', C, { ...base, maxTeamSize: 5 }),
  st('create: year 1999', 'POST', C, { ...base, year: 1999 }),
  st('create: ends before it starts', 'POST', C, { ...base, endDate: iso(4 * DAY) }),
  st('create: not a date', 'POST', C, { ...base, startDate: 'soon' }),
  st('create: a short name', 'POST', C, { ...base, name: ' ab ' }),
  st('create: an unknown level', 'POST', C, { ...base, level: 'galactic' }),
  st('create: a bad gender in age groups', 'POST', C, { ...base, ageGroups: [{ gender: 'X', ageGroup: 'Under14' }] }),
  st('create: a bad age group', 'POST', C, { ...base, ageGroups: [{ gender: 'Male', ageGroup: 'Under99' }] }),
  st('create: a bad status', 'POST', C, { ...base, status: 'paused' }),
  st('create: custom age groups without a name', 'POST', C, { ...base, customAgeGroups: [{ minAge: 3 }] }),
  st('create: apparatusByGender not an object', 'POST', C, { ...base, apparatusByGender: 'pole' }),
  // ---- create: the service
  st('create: hanging is not a women\'s event', 'POST', C, { ...base, apparatusByGender: { competition_1: { Female: ['Hanging Mallakhamb'] } } }),
  st('create: an unknown type in apparatusByGender', 'POST', C, { ...base, apparatusByGender: { competition_4: {} } }),
  st('create: an unknown apparatus in apparatusByGender', 'POST', C, { ...base, apparatusByGender: { competition_1: { Male: ['Bars'] } } }),
  st('create: no apparatus for a type', 'POST', C, { ...base, apparatusByGender: { competition_1: {} } }),
  st('create: a gender entry that is not a list', 'POST', C, { ...base, apparatusByGender: { competition_1: { Male: 'Pole Mallakhamb' } } }),
  st('create: a custom group the meet does not define (custom groups are the Super Admin\'s route)', 'POST', C,
    { ...base, customAgeGroups: [{ label: 'Vets' }], ageGroups: [{ gender: 'Male', ageGroup: 'CustomVets' }] }),
  st('create', 'POST', C, {
    ...base,
    description: '  A <i>meet</i> & more ',
    maxTeamSize: '6',
    ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }, { gender: 'Male', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under12' }],
    apparatusByGender: { competition_1: { Male: ['Rope Mallakhamb', 'Pole Mallakhamb', 'Rope Mallakhamb'], Female: ['Rope Mallakhamb'] } },
    registrationOpenDate: iso(DAY), feeDueDate: iso(2 * DAY), lateFee: 300, playerFee: 400,
    apparatusFees: { competition_1: '250' },
    status: 'completed', createdBy: '64a0000000000000000000c1', isDeleted: true, admins: [], foo: 'bar',
  }),
  st('create: the same meet again', 'POST', C, { ...base }),
  st('create: already over', 'POST', C, { ...base, name: 'Past Meet', playerFee: 0, startDate: iso(-5 * DAY), endDate: iso(-4 * DAY) }),
  st('create: running now, two types by apparatusConfig', 'POST', C, {
    ...base, name: 'Live Meet', playerFee: 250, startDate: iso(-DAY), endDate: iso(DAY), competitionTypes: ['competition_1', 'competition_3'],
    apparatusConfig: { competition_1: ['Pole Mallakhamb'], competition_3: ['Rope Mallakhamb'] },
  }),
  st('list: after (the cache was cleared)', 'GET', `${C}?limit=3`),
  { name: 'admin: create refused', actor: 'admin', method: 'POST', path: C, userType: 'admin', body: { ...base, name: 'Admin Meet' } },
  { name: 'coach: create refused', actor: 'coach', method: 'POST', path: C, userType: 'coach', body: { ...base, name: 'Coach Meet' } },
  // ---- update
  st('get: one (cached)', 'GET', `${C}/${mid(5)}`),
  st('update: not an id', 'PUT', `${C}/nope`, { name: 'Whatever' }),
  st('update: no such meet', 'PUT', `${C}/64e00000000000000000e0ff`, { name: 'Whatever' }),
  st('update: a deleted meet', 'PUT', `${C}/${mid(4)}`, { name: 'Whatever' }),
  st('update: a short name', 'PUT', `${C}/${mid(1)}`, { name: 'ab' }),
  st('update: a bad level', 'PUT', `${C}/${mid(1)}`, { level: 'x' }),
  st('update: ends before the new start', 'PUT', `${C}/${mid(1)}`, { startDate: iso(5 * DAY), endDate: iso(4 * DAY) }),
  st('update: starts after the stored end', 'PUT', `${C}/${mid(1)}`, { startDate: iso(30 * DAY) }),
  st('update: protected and fee fields dropped', 'PUT', `${C}/${mid(1)}`, {
    name: 'Pune  Open <b>2</b>', place: ' Pune ', level: ' state ', year: '2028', isDeleted: true, createdBy: '64a0000000000000000000c1',
    registeredTeams: [{ team: '64f0000000000000000000f1' }], lateFee: 50, customAgeGroups: [], foo: 1,
  }),
  st('update: apparatus for the stored types, one missing', 'PUT', `${C}/${mid(1)}`, { apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb'] } } }),
  st('update: apparatus for the stored types', 'PUT', `${C}/${mid(1)}`, {
    apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb'] }, competition_2: { Female: ['Rope Mallakhamb', 'Pole Mallakhamb'] } },
  }),
  st('update: the meet\'s own age group', 'PUT', `${C}/${mid(1)}`, { ageGroups: [{ gender: 'Male', ageGroup: 'CustomVeterans' }, { gender: 'Female', ageGroup: 'Under16' }] }),
  st('update: a custom group it does not define', 'PUT', `${C}/${mid(1)}`, { ageGroups: [{ gender: 'Male', ageGroup: 'CustomNope' }] }),
  st('update: a custom group named like a COP one', 'PUT', `${C}/${mid(1)}`, { ageGroups: [{ gender: 'Male', ageGroup: 'CustomUnder10' }] }),
  st('update: the status through update, no team size', 'PUT', `${C}/${mid(1)}`, { status: 'ongoing', maxTeamSize: null }),
  st('update: the cached one', 'PUT', `${C}/${mid(5)}`, { description: 'Now described' }),
  st('get: one again (the cache was cleared)', 'GET', `${C}/${mid(5)}`),
  { name: 'admin: update refused', actor: 'admin', method: 'PUT', path: `${C}/${mid(5)}`, userType: 'admin', body: { name: 'Admin Name' } },
  // ---- status
  st('status: not an id', 'PATCH', `${C}/nope/status`, { status: 'ongoing' }),
  st('status: none', 'PATCH', `${C}/${mid(5)}/status`, {}),
  st('status: not one', 'PATCH', `${C}/${mid(5)}/status`, { status: 'paused' }),
  st('status: no such meet', 'PATCH', `${C}/64e00000000000000000e0ff/status`, { status: 'upcoming' }),
  st('status: a deleted meet', 'PATCH', `${C}/${mid(4)}/status`, { status: 'upcoming' }),
  st('status: ongoing before the start', 'PATCH', `${C}/${mid(5)}/status`, { status: 'ongoing' }),
  st('status: completed before the end', 'PATCH', `${C}/${mid(5)}/status`, { status: ' completed ' }),
  st('status: upcoming', 'PATCH', `${C}/${mid(5)}/status`, { status: 'upcoming' }),
  st('status: a running meet completed', 'PATCH', `${C}/${mid(2)}/status`, { status: 'completed' }),
  st('status: a running meet back to upcoming', 'PATCH', `${C}/${mid(2)}/status`, { status: 'upcoming' }),
  st('status: a running meet ongoing', 'PATCH', `${C}/${mid(2)}/status`, { status: 'ongoing' }),
  st('status: a finished meet completed', 'PATCH', `${C}/${mid(3)}/status`, { status: 'completed' }),
  st('status: completed at the very end', 'PATCH', `${C}/${mid(6)}/status`, { status: 'completed' }),
  // ---- delete
  st('delete: not an id', 'DELETE', `${C}/nope`),
  st('delete: a running meet', 'DELETE', `${C}/${mid(2)}`),
  st('delete: a finished meet', 'DELETE', `${C}/${mid(3)}`),
  { name: 'admin: delete refused', actor: 'admin', method: 'DELETE', path: `${C}/${mid(5)}`, userType: 'admin' },
  st('delete', 'DELETE', `${C}/${mid(5)}`),
  st('delete: again', 'DELETE', `${C}/${mid(5)}`),
  st('list: at the end', 'GET', `${C}?limit=20`),
];

recordSteps({
  label: 'competitionwrites',
  script: 'competitionwrites.js',
  out: OUT,
  mongoPort: 27154,
  nodePort: 5133,
  db: 'twin_test_competitionwrites_e2e',
  collections: ['competitions', 'admins'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
