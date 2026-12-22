#!/usr/bin/env node
'use strict';
/**
 * Reset log and email ledger oracle (sync decb4c0, batch 2): Node's real server in production with EMAIL_PROVIDER=none
 * and EMAIL_CAPTURE=true. Every reset code and email-change code OTPService issues leaves a passwordresetrequests row
 * (the code AES-GCM encrypted, how its email ended, closed when it is used, replaced, burnt by five wrong guesses or
 * cancelled; a forgotten password for an account with no address is a row with no code that leaves a desk code valid),
 * and every send is a row in emailsendlogs under its kind: contract/resetlog.json.
 *
 * The ciphertext is random (a fresh IV): shown as <enc v1>, as the other oracles show a bcrypt hash.
 *
 *   node contract/resetlog.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'resetlog.json');
const A = '/api/auth';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.players.push(
    { _id: L.oid('64a00000000000000000dd01'), firstName: 'Nim', lastName: 'Mail', loginId: 'nim.mail.030310', emailType: 'none', password: L.hash('Player-Pass-4'), gender: 'Male', dateOfBirth: L.date(Date.UTC(2010, 2, 3)), isActive: true, levelTeams: [], ...base },
    { _id: L.oid('64a00000000000000000dd02'), firstName: 'Bo', lastName: 'Broken', loginId: 'bo.broken.010110', emailType: 'self', email: 'not-an-address', password: L.hash('Player-Pass-5'), gender: 'Male', dateOfBirth: L.date(Date.UTC(2010, 0, 1)), isActive: true, levelTeams: [], ...base },
  );
  s.coaches.push({ _id: L.oid('64a0000000000000000000c2'), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base });
  s.admins.push({ _id: L.oid('64a0000000000000000000a6'), name: 'Zed Admin', email: 'zed@x.io', password: L.hash('Admin-Pass-6'), role: 'admin', isActive: true, competitions: [], ...base });
  return s;
}

const post = (name, actor, p, body, userType) => ({ name, actor, method: 'POST', path: p, body, ...(userType ? { userType } : {}) });
const forgot = (name, identifier, userType) => post(name, 'anon', `${A}/forgot-password`, { identifier, ...(userType ? { userType } : {}) });
const verify = (name, identifier, otp, userType) => post(name, 'anon', `${A}/verify-otp`, { identifier, otp, ...(userType ? { userType } : {}) });

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  post('coach: signs in', 'coach', L.P.coach, { email: 'co@x.io', password: 'Coach-Pass-2' }),
  // ---- a code, a second one that replaces it, the reset that spends it
  forgot('forgot: the coach (row, mail, ledger)', 'co@x.io', 'coach'),
  forgot('forgot: the coach again (the first row is superseded)', 'co@x.io', 'coach'),
  verify('verify: the replaced code is wrong', 'co@x.io', '<otp#1>', 'coach'),
  verify('verify: the new code', 'co@x.io', '<otp#2>', 'coach'),
  post('reset: the coach (the row is used, a notice is mailed)', 'anon', `${A}/reset-password-otp`, { identifier: 'co@x.io', otp: '<otp#2>', password: 'Coach-Reset-1', userType: 'coach' }),
  // ---- five wrong guesses burn a code
  forgot('forgot: a player by Player ID', 'pia.one.010110', 'player'),
  verify('guess 1', 'pia.one.010110', '000001'),
  verify('guess 2', 'pia.one.010110', '000002'),
  verify('guess 3', 'pia.one.010110', '000003'),
  verify('guess 4', 'pia.one.010110', '000004'),
  verify('guess 5 (the row is closed, its copy wiped)', 'pia.one.010110', '000005'),
  // ---- the other account types
  forgot('forgot: an admin', 'zed@x.io', 'admin'),
  forgot('forgot: a judge', 'judge@x.test', 'judge'),
  forgot('forgot: a shared address (a code, and the guardian\'s Player IDs)', 'kid@x.test'),
  forgot('forgot: nobody (no row, no mail)', 'ghost@x.io'),
  forgot('forgot: an address that is not one (a row that failed, no mail)', 'bo.broken.010110'),
  // ---- an account with no address: a row with no code; a desk code stays valid
  forgot('forgot: a player with no email (a row, no code)', 'nim.mail.030310'),
  post('desk: the super admin makes a code for her', 'super', '/api/superadmin/helpdesk/accounts/player/64a00000000000000000dd01/code', undefined, 'superadmin'),
  forgot('forgot: the same player again (the desk code is not superseded)', 'nim.mail.030310'),
  post('reset: with the desk code', 'anon', `${A}/reset-password-otp`, { identifier: 'nim.mail.030310', otp: '<otp#8>', password: 'Nim-Reset-1' }),
  // ---- an email change: a code to the new address, spent; another, cancelled
  post('coach: asks for a new address (row, mail to it, ledger)', 'coach', `${A}/me/email`, { newEmail: 'Cy.New@x.io', currentPassword: 'Coach-Reset-1' }, 'coach'),
  post('coach: confirms it (the row is used, a notice is mailed)', 'coach', `${A}/me/email/confirm`, { code: '<code#1>' }, 'coach'),
  post('coach: asks for another address', 'coach', `${A}/me/email`, { newEmail: 'cy.third@x.io', currentPassword: 'Coach-Reset-1' }, 'coach'),
  { name: 'coach: cancels it (the row is cancelled)', actor: 'coach', method: 'DELETE', path: `${A}/me/email`, userType: 'coach', body: {} },
  post('coach: asks again, the older row is superseded', 'coach', `${A}/me/email`, { newEmail: 'cy.fourth@x.io', currentPassword: 'Coach-Reset-1' }, 'coach'),
  post('coach: a wrong confirmation code leaves the row open', 'coach', `${A}/me/email/confirm`, { code: '000000' }, 'coach'),
  { name: 'super: the Help Desk list after all of it', actor: 'super', method: 'GET', path: '/api/superadmin/helpdesk/requests', userType: 'superadmin' },
];

recordSteps({
  label: 'resetlog',
  script: 'resetlog.js',
  out: OUT,
  mongoPort: 27226,
  nodePort: 5199,
  db: 'twin_test_resetlog_e2e',
  collections: ['passwordresetrequests', 'emailsendlogs', 'emailsettings', 'e2e_outbox', 'coaches', 'players', 'admins', 'judges', 'accountrequests', 'auditlogs'],
  seed: seed(),
  steps: STEPS.map((s) => (/helpdesk\/requests$/.test(s.path) ? { ...s, sortKeys: ['byKind'] } : s)),
  settle: (s) => (s.method !== 'GET' ? 300 : 0),
  recordIndexes: true,
  unorderedDocs: ['emailsendlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
