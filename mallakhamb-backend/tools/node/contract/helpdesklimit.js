#!/usr/bin/env node
'use strict';
/**
 * Password Help Desk write limit (sync decb4c0, batch 2): the writes of /api/admin/helpdesk and /api/superadmin/helpdesk
 * are limited to 30 an hour per signed-in user, one limiter for each mount (password-helpdesk.routes.js writeLimit, which
 * counts a request the validators then refuse, and not a read). The 31st write is a 429 RATE_LIMIT_EXCEEDED with the
 * RateLimit headers; every answer before it carries them too: contract/helpdesklimit.json.
 *
 *   node contract/helpdesklimit.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'helpdesklimit.json');

const writes = (actor, userType, base, n) => Array.from({ length: n }, (_, i) => ({
  name: `${actor}: write ${i + 1}`, actor, method: 'POST', path: `${base}/accounts/coach/nope/code`, userType,
}));

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: a read is not counted', actor: 'admin', method: 'GET', path: '/api/admin/helpdesk/requests', userType: 'admin' },
  ...writes('admin', 'admin', '/api/admin/helpdesk', 31),
  { name: 'admin: a read is still answered', actor: 'admin', method: 'GET', path: '/api/admin/helpdesk/requests', userType: 'admin' },
  { name: 'admin: the temporary password is limited too', actor: 'admin', method: 'POST', path: '/api/admin/helpdesk/accounts/coach/nope/temporary-password', userType: 'admin', body: {} },
  { name: 'admin: so is the email change', actor: 'admin', method: 'POST', path: '/api/admin/helpdesk/accounts/coach/nope/email', userType: 'admin', body: {} },
  // the Super Admin's mount has its own count
  ...writes('super', 'superadmin', '/api/superadmin/helpdesk', 30),
  { name: 'super: the email limit is the 31st', actor: 'super', method: 'PUT', path: '/api/superadmin/helpdesk/email-settings', userType: 'superadmin', body: {} },
  { name: 'super: the admin door has its own count', actor: 'super', method: 'POST', path: '/api/admin/helpdesk/accounts/coach/nope/code', userType: 'superadmin' },
];

recordSteps({
  label: 'helpdesklimit',
  script: 'helpdesklimit.js',
  out: OUT,
  mongoPort: 27224,
  nodePort: 5197,
  db: 'twin_test_helpdesklimit_e2e',
  collections: ['passwordresetrequests'],
  seed: L.accounts(),
  steps: STEPS,
  settle: () => 0,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
