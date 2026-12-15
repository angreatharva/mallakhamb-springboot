#!/usr/bin/env node
'use strict';
/**
 * History oracle (Stage 4 wave 4a, competition C4b): Node's real server in production (contract/login.js's settings)
 * answering GET /api/superadmin/history (filters, search, paging) and POST /api/superadmin/history/:logId/undo, which
 * replays a field edit through the service that made it (admins, accounts, team renames): contract/history.json.
 *
 *   node contract/history.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'history.json');
const lid = (n) => `64d00000000000000000a0${String(n).padStart(2, '0')}`;
const mid = (n) => `64e0000000000000000000e${n}`;
const H = '/api/superadmin/history';
const SUPER = '64a0000000000000000000a2';

function seed() {
  const s = L.accounts();
  const at = (min) => L.date(L.NOW - min * 60000);
  s.teams = [{ _id: L.oid('64f0000000000000000000f1'), name: 'Tigers', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, createdAt: at(9000), updatedAt: at(9000), __v: 0 }];
  const fix = (n, minutesAgo, resource, resourceId, action, details, extra = {}) => ({
    _id: L.oid(lid(n)), adminId: L.oid(SUPER), adminType: 'superadmin', action, resource, resourceId,
    details: { correction: true, entity: resource, label: null, reason: null, changes: [], undo: null, competition: null, actorName: 'Sam Super', ...details },
    createdAt: at(minutesAgo), __v: 0, ...extra,
  });
  s.auditlogs = [
    fix(1, 90, 'admin', '64a0000000000000000000a3', 'ADMIN_UPDATED', { label: 'Ina Inactive', reason: 'Typo fix', changes: [{ field: 'name', from: 'Ina Old', to: 'Ina Inactive' }], undo: { name: 'Ina Old' } }),
    fix(2, 80, 'player', '64a0000000000000000000d1', 'ACCOUNT_UPDATED', { label: 'Pia One', reason: 'Spelling', changes: [{ field: 'firstName', from: 'Piya', to: 'Pia' }], undo: { firstName: 'Piya' } }),
    fix(3, 70, 'team', '64f0000000000000000000f1', 'TEAM_RENAMED', { label: 'Tigers', reason: 'New name a.b', changes: [{ field: 'name', from: 'Old Tigers', to: 'Tigers' }], undo: { name: 'Old Tigers' }, competition: mid(1) }),
    fix(4, 60, 'team', '64f0000000000000000000f1', 'TEAM_COACH_CHANGED', { label: 'Tigers', reason: 'A bad season', changes: [{ field: 'coach', from: 'A', to: 'B' }] }),
    fix(5, 50, 'coach', '64a0000000000000000000c1', 'ACCOUNT_UPDATED', { label: 'Cy Coach', reason: 'Phone', changes: [{ field: 'phone', from: '9000000099', to: '9000000001' }], undo: { phone: '9000000099' }, undoneAt: at(40), undoneBy: SUPER }),
    fix(6, 45, 'team', '64f0000000000000000000f1', 'TEAM_UPDATED', { label: 'Tigers', reason: 'Odd one', undo: { coach: '64a0000000000000000000c1' } }),
    fix(7, 30, 'competition', mid(1), 'COMPETITION_UPDATED', { label: 'Pune Open', reason: 'Dates', undo: { name: 'Pune' }, competition: mid(1) }),
    // an audited action that is not a correction: its details are shown as they are
    { _id: L.oid(lid(8)), adminId: L.oid(SUPER), adminType: 'superadmin', action: 'PLAYER_TEAM_SET', resource: 'player', resourceId: '64a0000000000000000000d2', details: { level: 'state', team: 'Tigers', competition: mid(1) }, createdAt: at(20), __v: 0 },
    // sign-ins are left out of History
    { _id: L.oid(lid(9)), adminId: L.oid(SUPER), adminType: 'superadmin', action: 'LOGIN', resource: 'session', details: {}, createdAt: at(10), __v: 0 },
  ];
  return s;
}

const st = (name, method, p, body) => ({ name, actor: 'super', method, path: p, userType: 'superadmin', ...(body !== undefined ? { body } : {}) });
const R = 'Put it back';

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  // ---- the list (the sign-ins above are audited too, and left out)
  st('history', 'GET', H),
  st('history: corrections only', 'GET', `${H}?correctionsOnly=true`),
  st('history: a kind', 'GET', `${H}?entity=team`),
  st('history: one record', 'GET', `${H}?entityId=64a0000000000000000000d1`),
  st('history: one meet', 'GET', `${H}?competitionId=${mid(1)}`),
  st('history: a search', 'GET', `${H}?q=TYPO`),
  st('history: regex characters are literal', 'GET', `${H}?q=a.b`),
  st('history: a page of two', 'GET', `${H}?limit=2&page=2`),
  st('history: odd paging', 'GET', `${H}?limit=abc&page=-3`),
  st('history: a limit past 200', 'GET', `${H}?limit=500`),
  { name: 'admin: history refused', actor: 'admin', method: 'GET', path: H, userType: 'admin' },
  // ---- undo
  st('undo: not an id', 'POST', `${H}/nope/undo`, { reason: R }),
  st('undo: no reason', 'POST', `${H}/${lid(1)}/undo`, {}),
  st('undo: no such entry', 'POST', `${H}/64d00000000000000000a0ff/undo`, { reason: R }),
  st('undo: a change with no undo', 'POST', `${H}/${lid(4)}/undo`, { reason: R }),
  st('undo: already undone', 'POST', `${H}/${lid(5)}/undo`, { reason: R }),
  st('undo: a team change that is not a rename', 'POST', `${H}/${lid(6)}/undo`, { reason: R }),
  st('undo: a kind with no undo', 'POST', `${H}/${lid(7)}/undo`, { reason: R }),
  st('undo: an admin edit', 'POST', `${H}/${lid(1)}/undo`, { reason: '  Put it back  ' }),
  st('undo: the same again', 'POST', `${H}/${lid(1)}/undo`, { reason: R }),
  st('undo: a player edit', 'POST', `${H}/${lid(2)}/undo`, { reason: R }),
  st('undo: a team rename', 'POST', `${H}/${lid(3)}/undo`, { reason: R }),
  st('history: after', 'GET', `${H}?limit=6`),
];

recordSteps({
  label: 'history',
  script: 'history.js',
  out: OUT,
  mongoPort: 27162,
  nodePort: 5137,
  db: 'twin_test_history_e2e',
  collections: ['auditlogs', 'admins', 'players', 'teams'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 150 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
