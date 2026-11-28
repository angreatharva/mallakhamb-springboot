#!/usr/bin/env node
'use strict';
/**
 * Super-admin management oracle (identity I6g-1, K77): Node's real server in production (contract/login.js's settings)
 * answering the super admin's admin and coach tables: GET/POST /api/superadmin/admins, PUT/DELETE
 * /api/superadmin/admins/:adminId, GET /api/superadmin/coaches, PUT /api/superadmin/coaches/:coachId/status.
 * Every change is a correction in the audit log (a field diff, an undo when it can be undone). contract/superadmins.json.
 *
 *   node contract/superadmins.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'superadmins.json');
const A = '/api/superadmin/admins';
const C = '/api/superadmin/coaches';
const aid = (n) => `64a0000000000000000000a${n}`;

function seed() {
  const s = L.accounts();
  // distinct creation times, so the newest-first tables have one order
  s.admins = s.admins.map((a, i) => ({ ...a, createdAt: L.date(L.NOW - (10 - i) * 864e5) }));
  const base = { updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.coaches = [
    ...s.coaches.map((c) => ({ ...c, createdAt: L.date(L.NOW - 5 * 864e5) })),
    { _id: L.oid('64a0000000000000000000c2'), firstName: 'Old', lastName: '', email: 'old@x.io', password: L.hash('Coach-Pass-2'), isActive: false, createdAt: L.date(L.NOW - 2 * 864e5), ...base },
  ];
  return s;
}

const st = (name, actor, method, p, body, userType = 'superadmin') => ({ name, actor, method, path: p, userType, ...(body !== undefined ? { body } : {}) });

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  st('admins: list', 'super', 'GET', A),
  st('create: a second Super Admin refused', 'super', 'POST', A, { name: 'Two', email: 'two@x.io', password: 'Admin-Pass-9', role: 'superadmin' }),
  st('create: an admin', 'super', 'POST', A, { name: 'New Admin', email: 'New.Admin@x.io', password: 'Admin-Pass-9', role: 'admin', isActive: false }),
  st('create: the address again', 'super', 'POST', A, { name: 'Again', email: 'new.admin@x.io', password: 'Admin-Pass-9' }),
  st('update: name and email', 'super', 'PUT', `${A}/${aid(1)}`, { name: ' Ada Two ', email: ' ADA2@x.test ', reason: 'Typo in the name', loginAttempts: 0, competitions: [] }),
  st('update: made a Super Admin', 'super', 'PUT', `${A}/${aid(1)}`, { role: 'superadmin' }),
  st('update: the Super Admin deactivated', 'super', 'PUT', `${A}/${aid(2)}`, { isActive: false }),
  st('update: a short password', 'super', 'PUT', `${A}/${aid(1)}`, { password: 'short' }),
  st('update: a new password', 'super', 'PUT', `${A}/${aid(1)}`, { password: 'Admin-Pass-7', reason: 'Forgot it' }),
  st('update: reactivated', 'super', 'PUT', `${A}/${aid(3)}`, { isActive: 'true' }),
  st('update: no change', 'super', 'PUT', `${A}/${aid(3)}`, {}),
  st('update: no such admin', 'super', 'PUT', `${A}/64a00000000000000000a0ff`, { name: 'x' }),
  st('update: not an id', 'super', 'PUT', `${A}/nope`, { name: 'x' }),
  st('delete: the Super Admin', 'super', 'DELETE', `${A}/${aid(2)}`),
  st('delete: an admin', 'super', 'DELETE', `${A}/${aid(4)}`),
  st('delete: again', 'super', 'DELETE', `${A}/${aid(4)}`),
  st('admins: list after', 'super', 'GET', A),
  { name: 'admin (new): signs in with the new password', actor: 'ada', method: 'POST', path: L.P.admin, body: { email: 'ada2@x.test', password: 'Admin-Pass-7' } },
  st('coaches: list', 'super', 'GET', C),
  st('coach status: deactivate refused', 'super', 'PUT', `${C}/64a0000000000000000000c1/status`, { isActive: false }),
  st('coach status: activated', 'super', 'PUT', `${C}/64a0000000000000000000c2/status`, { isActive: true }),
  st('coach status: no such coach', 'super', 'PUT', `${C}/64a00000000000000000c0ff/status`, { isActive: 'true' }),
  st('coach status: not an id', 'super', 'PUT', `${C}/nope/status`, { isActive: true }),
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'inactive@x.test', password: 'Admin-Pass-1' } },
  st('admin: the admins table refused', 'admin', 'GET', A, undefined, 'admin'),
];

recordSteps({
  label: 'superadmins',
  script: 'superadmins.js',
  out: OUT,
  mongoPort: 27144,
  nodePort: 5128,
  db: 'twin_test_superadmins_e2e',
  collections: ['admins', 'coaches', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
