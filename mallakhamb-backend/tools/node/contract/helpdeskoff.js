#!/usr/bin/env node
'use strict';
/**
 * Password Help Desk switched off (sync decb4c0, batch 2): PASSWORD_HELPDESK_ENABLED=false answers every helpdesk route
 * 404 NOT_FOUND after the sign-in and role checks (and before the limiter and the validators), and the reset log writes
 * nothing: a forgotten password and an email change leave no passwordresetrequests row, no readable copy of any code
 * exists anywhere: contract/helpdeskoff.json.
 *
 *   node contract/helpdeskoff.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'helpdeskoff.json');
const A = '/api/admin/helpdesk';
const S = '/api/superadmin/helpdesk';

function seed() {
  const s = L.accounts();
  s.coaches.push({ _id: L.oid('64a0000000000000000000c2'), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 });
  return s;
}

const STEPS = [
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.test', password: 'Admin-Pass-1' } },
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'co@x.io', password: 'Coach-Pass-2' } },
  { name: 'admin: the list is off', actor: 'admin', method: 'GET', path: `${A}/requests`, userType: 'admin' },
  { name: 'admin: the search is off (before its validator)', actor: 'admin', method: 'GET', path: `${A}/accounts`, userType: 'admin' },
  { name: 'admin: a code is off (before its validator)', actor: 'admin', method: 'POST', path: `${A}/accounts/bogus/nope/code`, userType: 'admin' },
  { name: 'admin: a temporary password is off', actor: 'admin', method: 'POST', path: `${A}/accounts/coach/64a0000000000000000000c2/temporary-password`, userType: 'admin', body: { reason: 'Locked out' } },
  { name: 'admin: an email change is off', actor: 'admin', method: 'POST', path: `${A}/accounts/coach/64a0000000000000000000c2/email`, userType: 'admin', body: { email: 'n@x.io', reason: 'Locked out' } },
  { name: 'super: the list is off', actor: 'super', method: 'GET', path: `${S}/requests`, userType: 'superadmin' },
  { name: 'super: the email limit is off', actor: 'super', method: 'PUT', path: `${S}/email-settings`, userType: 'superadmin', body: { dailyLimit: 400, reserve: 40, reason: 'Locked out' } },
  { name: 'coach: refused before the switch', actor: 'coach', method: 'GET', path: `${A}/requests`, userType: 'coach' },
  { name: 'signed out: refused before the switch', actor: 'anon', method: 'GET', path: `${A}/requests` },
  // the log writes nothing
  { name: 'forgot: the coach asks for a code', actor: 'anon', method: 'POST', path: '/api/auth/forgot-password', body: { identifier: 'co@x.io', userType: 'coach' } },
  { name: 'coach: asks for a new address', actor: 'coach', method: 'POST', path: '/api/auth/me/email', userType: 'coach', body: { newEmail: 'cy.new@x.io', currentPassword: 'Coach-Pass-2' } },
  { name: 'reset: the coach uses the code', actor: 'anon', method: 'POST', path: '/api/auth/reset-password-otp', body: { identifier: 'co@x.io', otp: '<otp#1>', password: 'Coach-Reset-1', userType: 'coach' } },
];

recordSteps({
  label: 'helpdeskoff',
  script: 'helpdeskoff.js',
  out: OUT,
  mongoPort: 27225,
  nodePort: 5198,
  db: 'twin_test_helpdeskoff_e2e',
  collections: ['coaches', 'passwordresetrequests', 'accountrequests', 'emailsendlogs', 'e2e_outbox'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 300 : 0),
  unorderedDocs: ['emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true', PASSWORD_HELPDESK_ENABLED: 'false' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
