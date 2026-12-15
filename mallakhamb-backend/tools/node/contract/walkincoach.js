#!/usr/bin/env node
'use strict';
/**
 * Walk-in desk, the coach steps (Stage 4, walkin W1): Node's real server in production (contract/login.js's settings)
 * answering an Admin or Super Admin at /api/desk: the meets taking entries now, finding and creating a coach, the
 * coach's default player password (read and set) and the coach's team: contract/walkincoach.json.
 *
 *   node contract/walkincoach.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'walkincoach.json');
const COMP = '64c000000000000000000009';
const COMP_A = '64c0000000000000000000ca';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const COMP_E = '64c0000000000000000000ce';
const C1 = '64a0000000000000000000c1';
const C2 = '64a0000000000000000000c2';
const C3 = '64a0000000000000000000c3';
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.coaches.push(
    { _id: L.oid(C2), firstName: 'Dee', lastName: 'Desk', email: 'dee@x.test', password: L.hash('Coach-Pass-2'), isActive: false, ...base },
    { _id: L.oid(C3), firstName: 'Cyra', lastName: 'Zed', email: 'cyra@x.test', phone: '+91 90000 00003', password: L.hash('Coach-Pass-3'), isActive: true, ...base },
  );
  s.teams = [
    { _id: L.oid('64f0000000000000000000f1'), name: 'Tigers', coach: L.oid(C1), isActive: true, ...base, createdAt: L.date(L.NOW - 3 * DAY) },
    { _id: L.oid('64f0000000000000000000f2'), name: 'Lions', coach: L.oid(C1), isActive: true, ...base, createdAt: L.date(L.NOW - 2 * DAY) },
    { _id: L.oid('64f0000000000000000000f3'), name: 'Old Tigers', coach: L.oid(C3), isActive: false, ...base },
  ];
  const meet = (id) => s.competitions.find((c) => c._id.$oid === id);
  // taking entries, late: the fee was due two days ago
  Object.assign(meet(COMP_A), { isDeleted: false, feeDueDate: L.date(L.NOW - 2 * DAY), playerFee: 500, maxTeamSize: 5 });
  s.competitions.push(
    // the admin's own meet, open
    { _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), registrationOpenDate: L.date(L.NOW - 9 * DAY), playerFee: 300, lateFee: 0, isDeleted: false, ...base },
    // over
    { _id: L.oid(COMP_C), name: 'Last Month', level: 'state', place: 'Pune', startDate: L.date(L.NOW - 30 * DAY), endDate: L.date(L.NOW - 29 * DAY), isDeleted: false, ...base },
    // not open yet
    { _id: L.oid(COMP_E), name: 'Next Year', level: 'national', place: 'Delhi', startDate: L.date(L.NOW + 60 * DAY), endDate: L.date(L.NOW + 61 * DAY), registrationOpenDate: L.date(L.NOW + 20 * DAY), isDeleted: false, ...base },
  );
  return s;
}

const step = (actor, userType) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body ? { body } : {}) });
const ad = step('ada', 'admin');
const su = step('sam', 'superadmin');
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const pw = (id) => `/api/desk/coaches/${id}/player-default-password`;
const team = (id) => `/api/desk/coaches/${id}/team`;

const STEPS = [
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  signIn('coach', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  { name: 'coach: the desk refuses a coach', actor: 'coach', method: 'GET', path: '/api/desk/meets', userType: 'coach' },
  // ---- meets taking entries now
  ad('meets: only my own meet', 'GET', '/api/desk/meets'),
  su('meets: every open one, by start date', 'GET', '/api/desk/meets'),
  // ---- find a coach
  ad('find: neither q nor email', 'GET', '/api/desk/coaches'),
  ad('find: not an email', 'GET', '/api/desk/coaches?email=nope'),
  ad('find: by email (any case), with their newest team', 'GET', '/api/desk/coaches?email=%20COACH@X.TEST'),
  ad('find: no such email', 'GET', '/api/desk/coaches?email=nobody@x.test'),
  ad('find: q too short', 'GET', '/api/desk/coaches?q=c'),
  ad('find: q only spaces', 'GET', '/api/desk/coaches?q=%20%20%20'),
  ad('find: q by name, sorted', 'GET', '/api/desk/coaches?q=cy'),
  ad('find: q first and last name', 'GET', '/api/desk/coaches?q=Cy%20Co'),
  ad('find: q phone digits', 'GET', '/api/desk/coaches?q=9000-0000'),
  ad('find: q team name', 'GET', '/api/desk/coaches?q=tig'),
  ad('find: q email part', 'GET', '/api/desk/coaches?q=dee@'),
  ad('find: q regex characters are literal', 'GET', '/api/desk/coaches?q=(c'),
  ad('find: q wins over email', 'GET', '/api/desk/coaches?q=zzz&email=coach@x.test'),
  // ---- create a coach
  ad('create: nothing given', 'POST', '/api/desk/coaches', {}),
  ad('create: weak default player password', 'POST', '/api/desk/coaches', {
    firstName: 'Neo', lastName: 'Kid', email: 'neo@x.test', phone: '9876543210', password: 'Coach-Pass-9', playerDefaultPassword: 'weakpass',
  }),
  ad('create: email taken', 'POST', '/api/desk/coaches', {
    firstName: 'Neo', lastName: 'Kid', email: 'COACH@x.test', phone: '9876543210', password: 'Coach-Pass-9', playerDefaultPassword: 'Kids-Pass-1',
  }),
  // the Coach model's own rule wants a two- or three-letter top-level domain
  ad('create: a .test address the model refuses', 'POST', '/api/desk/coaches', {
    firstName: 'Neo', lastName: 'Kid', email: ' NEO@X.TEST ', phone: '9876543210', password: 'Coach-Pass-9', playerDefaultPassword: 'Kids-Pass-1',
  }),
  ad('create: a new coach (names escaped, email lower-cased)', 'POST', '/api/desk/coaches', {
    firstName: ' <b>Neo</b> ', lastName: "O'Kid", email: ' NEO@DESK.COM ', phone: '98765 43210', password: 'Coach-Pass-9', playerDefaultPassword: ' Kids-Pass-1 ',
  }),
  ad('find: the new coach, no team yet', 'GET', '/api/desk/coaches?email=neo@desk.com'),
  // ---- the default player password
  ad('read pw: not an id', 'GET', pw('nope')),
  ad('read pw: no such coach', 'GET', pw('64a0000000000000000000cf')),
  ad('read pw: set under another key (unreadable)', 'GET', pw(C1)),
  ad('read pw: never set', 'GET', pw(C2)),
  ad('set pw: not an id, weak, bad phone', 'PUT', pw('nope'), { playerDefaultPassword: 'weak', phone: '12' }),
  ad('set pw: no such coach', 'PUT', pw('64a0000000000000000000cf'), { playerDefaultPassword: 'Kids-Pass-1' }),
  ad('set pw: a coach with a phone keeps it', 'PUT', pw(C1), { playerDefaultPassword: 'Kids-Pass-2', phone: '9111111111' }),
  ad('read pw: readable now', 'GET', pw(C1)),
  su('set pw: a coach without a phone gets this one', 'PUT', pw(C2), { playerDefaultPassword: 'Kids-Pass-3', phone: ' 9222222222 ' }),
  su('set pw: no phone given', 'PUT', pw(C3), { playerDefaultPassword: 'Kids-Pass-4' }),
  // ---- the coach's team
  ad('team: not an id, no name', 'POST', team('nope'), {}),
  ad('team: no such coach', 'POST', team('64a0000000000000000000cf'), { name: 'Ghosts' }),
  ad('team: already has one (the newest)', 'POST', team(C1), { name: 'Another' }),
  ad('team: only an inactive one, so a new team (escaped, trimmed)', 'POST', team(C3), { name: ' <Z> Team ', description: ' a & b ' }),
  su('team: no team, no description', 'POST', team(C2), { name: 'Desk Team', description: '' }),
  su('team: again, the one just made', 'POST', team(C2), { name: 'Desk Team' }),
  ad('find: the coaches with their teams now', 'GET', '/api/desk/coaches?q=es'),
];

recordSteps({
  label: 'walkincoach',
  script: 'walkincoach.js',
  out: OUT,
  mongoPort: 27178,
  nodePort: 5150,
  db: 'twin_test_walkincoach_e2e',
  collections: ['coaches', 'teams', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: () => 0,
  recordIndexes: true,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
