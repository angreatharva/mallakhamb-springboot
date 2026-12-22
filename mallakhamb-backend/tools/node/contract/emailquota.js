#!/usr/bin/env node
'use strict';
/**
 * Email daily limit oracle (sync decb4c0, batch 2): while the shared "limit reached" flag (emailsettings.main
 * .quotaExhaustedUntil) is in the future, EmailService does not call the provider: every send is held and written to the
 * ledger as refused_quota, and the reset log notes the code as held_quota; the Help Desk banner reports the flag. A flag
 * that has lapsed counts for nothing: contract/emailquota.json.
 *
 *   node contract/emailquota.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'emailquota.json');
const A = '/api/auth';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.coaches.push({ _id: L.oid('64a0000000000000000000c2'), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base });
  s.coaches.push({ _id: L.oid('64a0000000000000000000c3'), firstName: 'Lo', lastName: 'Late', email: 'lo@x.io', phone: '9000000003', password: L.hash('Coach-Pass-3'), isActive: true, ...base });
  s.emailsettings = [{ _id: 'main', dailyLimit: 500, reserve: 100, quotaExhaustedUntil: L.date(L.NOW + 2 * 36e5), reservingUntil: null, reservingBy: null, updatedAt: null, updatedBy: null }];
  s.emailsendlogs = [{ _id: L.oid('64c000000000000000000001'), at: L.date(L.NOW - 36e5), kind: 'password_reset', account: 'main', competition: null, outcome: 'sent' }];
  return s;
}

const post = (name, actor, p, body, userType) => ({ name, actor, method: 'POST', path: p, body, ...(userType ? { userType } : {}) });

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  post('coach: signs in', 'coach', L.P.coach, { email: 'co@x.io', password: 'Coach-Pass-2' }),
  { name: 'super: the banner while the limit is reached', actor: 'super', method: 'GET', path: '/api/superadmin/helpdesk/requests', userType: 'superadmin', sortKeys: ['byKind'] },
  post('forgot: the code is held', 'anon', `${A}/forgot-password`, { identifier: 'co@x.io', userType: 'coach' }),
  { name: 'coach: a password change is held too', actor: 'coach', method: 'PUT', path: `${A}/me/password`, body: { currentPassword: 'Coach-Pass-2', newPassword: 'Coach-Pass-5' }, userType: 'coach' },
  post('coach: an email change code is held', 'coach', `${A}/me/email`, { newEmail: 'cy.new@x.io', currentPassword: 'Coach-Pass-5' }, 'coach'),
  post('forgot: another coach, held', 'anon', `${A}/forgot-password`, { identifier: 'lo@x.io', userType: 'coach' }),
  { name: 'super: the banner and the held codes', actor: 'super', method: 'GET', path: '/api/superadmin/helpdesk/requests', userType: 'superadmin', sortKeys: ['byKind'] },
  { name: 'super: raises the limit (the flag stays)', actor: 'super', method: 'PUT', path: '/api/superadmin/helpdesk/email-settings', userType: 'superadmin', body: { dailyLimit: 800, reserve: 80, reason: 'More room' }, sortKeys: ['byKind'] },
  post('forgot: still held after the change', 'anon', `${A}/forgot-password`, { identifier: 'co@x.io', userType: 'coach' }),
];

recordSteps({
  label: 'emailquota',
  script: 'emailquota.js',
  out: OUT,
  mongoPort: 27227,
  nodePort: 5200,
  db: 'twin_test_emailquota_e2e',
  collections: ['passwordresetrequests', 'emailsendlogs', 'emailsettings', 'e2e_outbox', 'coaches', 'accountrequests', 'auditlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 300 : 0),
  recordIndexes: true,
  unorderedDocs: ['emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
