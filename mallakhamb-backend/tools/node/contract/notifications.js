#!/usr/bin/env node
'use strict';
/**
 * Account mail oracle (Stage 4 wave 4a, notification N1): Node's real server in production (contract/login.js's
 * settings) with EMAIL_PROVIDER=none and EMAIL_CAPTURE=true, so every email it would send lands in e2e_outbox (to,
 * subject, text): a new player's Player ID, the reset code, the guardian's reminder, the password-changed notices,
 * the email-change code and the changed-address notice: contract/notifications.json.
 *
 * The codes are random; browser-steps.js recovers each from its stored hash (`<otp#n>`, `<code#n>`).
 *
 *   node contract/notifications.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'notifications.json');
const A = '/api/auth';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  // an x.io address: Mongoose's save refuses x.test (F43), and a password change saves
  // found by Player ID: a stored address in capitals (the outbox lower-cases it) and one that is not an address
  s.players.push(
    { _id: L.oid('64a00000000000000000dd01'), firstName: 'Uma', lastName: 'Upper', loginId: 'uma.upper.010110', emailType: 'self', email: 'Uma@X.IO', password: L.hash('Player-Pass-4'), gender: 'Female', isActive: true, levelTeams: [], ...base },
    { _id: L.oid('64a00000000000000000dd02'), firstName: 'Bo', lastName: 'Broken', loginId: 'bo.broken.010110', emailType: 'self', email: 'not-an-address', password: L.hash('Player-Pass-5'), gender: 'Male', isActive: true, levelTeams: [], ...base },
  );
  s.coaches.push({ _id: L.oid('64a0000000000000000000c2'), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base });
  return s;
}

const post = (name, actor, p, body, userType) => ({ name, actor, method: 'POST', path: p, body, ...(userType ? { userType } : {}) });
const forgot = (name, identifier, userType) => post(name, 'anon', `${A}/forgot-password`, { identifier, ...(userType ? { userType } : {}) });
const PLAYER = { firstName: 'Ravi', lastName: 'Kumar', email: 'ravi@x.io', phone: '9000000101', password: 'Player-Pass-9', gender: 'Male', dateOfBirth: '2000-05-06', guardianConsent: false };

const STEPS = [
  // ---- a new player: their Player ID
  post('player registers with an address', 'ravi', '/api/players/register', PLAYER),
  // ---- the coach: a password change, then a new address
  post('coach: signs in', 'coach', L.P.coach, { email: 'co@x.io', password: 'Coach-Pass-2' }),
  { name: 'coach: changes the password (a notice)', actor: 'coach', method: 'PUT', path: `${A}/me/password`, body: { currentPassword: 'Coach-Pass-2', newPassword: 'Coach-Pass-5' }, userType: 'coach' },
  post('coach: signs in again', 'coach', L.P.coach, { email: 'co@x.io', password: 'Coach-Pass-5' }),
  post('coach: asks for a new address (a code to it)', 'coach', `${A}/me/email`, { newEmail: 'Cy.New@x.io', currentPassword: 'Coach-Pass-5' }, 'coach'),
  post('coach: confirms it (a notice to the old one)', 'coach', `${A}/me/email/confirm`, { code: '<code#1>' }, 'coach'),
  // ---- forgotten passwords: the code, then the confirmation
  forgot('forgot: the coach (a code)', 'cy.new@x.io', 'coach'),
  post('reset: the coach (a notice)', 'anon', `${A}/reset-password-otp`, { identifier: 'cy.new@x.io', otp: '<otp#1>', password: 'Coach-Reset-1', userType: 'coach' }),
  forgot('forgot: an admin (her name in it)', 'admin@x.test', 'admin'),
  forgot('forgot: a judge (a first name in it)', 'judge@x.test', 'judge'),
  forgot('forgot: a shared address (the code, and the guardian\'s Player IDs)', 'kid@x.test'),
  forgot('forgot: nobody (no mail)', 'ghost@x.io'),
  forgot('forgot: by Player ID, an address in capitals', 'uma.upper.010110'),
  forgot('forgot: by Player ID, not an address (nothing sent)', 'bo.broken.010110'),
];

recordSteps({
  label: 'notifications',
  script: 'notifications.js',
  out: OUT,
  mongoPort: 27164,
  nodePort: 5138,
  db: 'twin_test_notifications_e2e',
  collections: ['e2e_outbox', 'coaches', 'admins', 'judges', 'players', 'accountrequests', 'emailsendlogs'],
  unorderedDocs: ['emailsendlogs'],
  seed: seed(),
  steps: STEPS,
  settle: (s) => (s.method !== 'GET' ? 300 : 0),
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
