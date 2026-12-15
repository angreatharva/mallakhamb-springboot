#!/usr/bin/env node
'use strict';
/**
 * Email-change oracle (identity I6d, K74): Node's real server in production (contract/login.js's settings) answering
 * POST /api/auth/me/email, POST /api/auth/me/email/confirm and DELETE /api/auth/me/email for every role:
 * contract/email.json.
 *
 * The code goes to the new address only; browser-steps.js recovers each from the request's stored hash (`<code#n>`).
 * Seeds add a second coach (an address that is taken), a player with no email who has a guardian on file, and an
 * email change whose code has expired.
 *
 *   node contract/email.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'email.json');
const J2 = '64a0000000000000000000b2';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.coaches = [...s.coaches, { _id: L.oid('64a0000000000000000000c2'), firstName: 'Co', lastName: 'Coach', email: 'co@x.io', phone: '9000000002', password: L.hash('Coach-Pass-2'), isActive: true, ...base }];
  s.players = [...s.players, {
    _id: L.oid('64a0000000000000000000d3'), firstName: 'Nim', lastName: 'Mail', loginId: 'nim.mail.030310', emailType: 'none', gender: 'Male',
    guardian: { name: 'Ma', relation: 'Mother', phone: '9000000333' }, password: L.hash('Player-Pass-3'), isActive: true, levelTeams: [], ...base,
  }];
  s.accountrequests = [{
    _id: L.oid('64d00000000000000000a001'), kind: 'email-change', userType: 'judge', user: L.oid(J2), status: 'awaiting-code', newEmail: 'nia.new@x.io', newEmailType: null,
    codeHash: 'f'.repeat(64), codeExpiresAt: L.date(L.NOW - 1000), attempts: 0, verifiedAt: null, decidedBy: { user: null, userType: null }, decidedAt: null,
    expiresAt: L.date(L.NOW + 36e5), ...base,
  }];
  return s;
}

const E = '/api/auth/me/email';
const req = (name, actor, userType, body) => ({ name, actor, method: 'POST', path: E, body, userType });
const confirm = (name, actor, userType, code) => ({ name, actor, method: 'POST', path: `${E}/confirm`, body: { code }, userType });
const signIn = (name, actor, p, body) => ({ name, actor, method: 'POST', path: p, body });
const account = (name, actor, userType) => ({ name, actor, method: 'GET', path: '/api/auth/me/account', userType });

const STEPS = [
  req('anonymous: refused', 'anon', undefined, { newEmail: 'a@x.io', currentPassword: 'x' }),
  // ---- a coach: validation, the password, the address, then two requests and the code
  signIn('coach: signs in', 'coach', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' }),
  req('coach: no address', 'coach', 'coach', { currentPassword: 'Coach-Pass-1' }),
  req('coach: not an address', 'coach', 'coach', { newEmail: 'nope', currentPassword: 'Coach-Pass-1' }),
  req('coach: no password', 'coach', 'coach', { newEmail: 'cy.new@x.io' }),
  req('coach: wrong password', 'coach', 'coach', { newEmail: 'cy.new@x.io', currentPassword: 'nope' }),
  req('coach: the address it has', 'coach', 'coach', { newEmail: ' COACH@x.test ', currentPassword: 'Coach-Pass-1' }),
  req('coach: an address another coach has', 'coach', 'coach', { newEmail: 'co@x.io', currentPassword: 'Coach-Pass-1' }),
  req('coach: change started', 'coach', 'coach', { newEmail: 'Cy.New@x.io', currentPassword: 'Coach-Pass-1' }),
  req('coach: started again (the first closed)', 'coach', 'coach', { newEmail: 'cy.newer@x.io', currentPassword: 'Coach-Pass-1' }),
  account('coach: own account, change pending', 'coach', 'coach'),
  confirm('coach: the closed change’s code', 'coach', 'coach', '<code#1>'),
  confirm('coach: code not six digits', 'coach', 'coach', 'abc'),
  confirm('coach: no code', 'coach', 'coach', undefined),
  confirm('coach: code confirmed', 'coach', 'coach', ' <code#2> '),
  account('coach: own account, new address', 'coach', 'coach'),
  req('coach: a 4-letter TLD the schema refuses', 'coach', 'coach', { newEmail: 'cy@x.info', currentPassword: 'Coach-Pass-1' }),
  confirm('coach: confirmed, the schema refuses it (F43)', 'coach', 'coach', '<code#3>'),
  // ---- players: their own address, a guardian's, and one with no email (the coach approves)
  signIn('player: signs in', 'pia', L.P.player, { identifier: 'kid@x.test', password: 'Player-Pass-1' }),
  req('player: a type that is not one', 'pia', 'player', { newEmail: 'pia.new@x.io', emailType: 'mum', currentPassword: 'Player-Pass-1' }),
  req('player: change started', 'pia', 'player', { newEmail: 'pia.new@x.io', emailType: 'self', currentPassword: 'Player-Pass-1' }),
  confirm('player: code confirmed', 'pia', 'player', '<code#4>'),
  signIn('guardian player: signs in', 'pat', L.P.player, { identifier: 'pat.two.020210', password: 'Player-Pass-2' }),
  req('guardian player: a guardian address, no guardian on file', 'pat', 'player', { newEmail: 'mum@x.io', emailType: 'guardian', currentPassword: 'Player-Pass-2' }),
  req('guardian player: its own, taken by a player', 'pat', 'player', { newEmail: 'pia.new@x.io', currentPassword: 'Player-Pass-2' }),
  req('guardian player: the same address, now its own', 'pat', 'player', { newEmail: 'kid@x.test', emailType: 'self', currentPassword: 'Player-Pass-2' }),
  signIn('no-email player: signs in', 'nim', L.P.player, { identifier: 'nim.mail.030310', password: 'Player-Pass-3' }),
  req('no-email player: a guardian address', 'nim', 'player', { newEmail: 'Ma@X.io', emailType: 'guardian', currentPassword: 'Player-Pass-3' }),
  confirm('no-email player: confirmed, waits for the coach', 'nim', 'player', '<code#6>'),
  account('no-email player: own account, waiting', 'nim', 'player'),
  confirm('no-email player: nothing left to confirm', 'nim', 'player', '<code#6>'),
  // ---- an admin cancels
  signIn('admin: signs in', 'admin', L.P.admin, { email: 'admin@x.test', password: 'Admin-Pass-1' }),
  { name: 'admin: cancel with nothing open', actor: 'admin', method: 'DELETE', path: E, userType: 'admin' },
  req('admin: change started', 'admin', 'admin', { newEmail: 'ada@x.example', currentPassword: 'Admin-Pass-1' }),
  { name: 'admin: cancelled', actor: 'admin', method: 'DELETE', path: E, userType: 'admin' },
  confirm('admin: the cancelled change', 'admin', 'admin', '<code#7>'),
  // ---- a judge: five wrong codes end it; an expired code
  signIn('judge: signs in', 'judge', L.P.judge, { email: 'judge@x.test', password: 'Judge-Pass-1' }),
  req('judge: change started', 'judge', 'judge', { newEmail: 'jo@x.io', currentPassword: 'Judge-Pass-1' }),
  confirm('judge: wrong 1', 'judge', 'judge', '000001'),
  confirm('judge: wrong 2', 'judge', 'judge', '000002'),
  confirm('judge: wrong 3', 'judge', 'judge', '000003'),
  confirm('judge: wrong 4', 'judge', 'judge', '000004'),
  confirm('judge: wrong 5 ends it', 'judge', 'judge', '000005'),
  confirm('judge: the right code, too late', 'judge', 'judge', '<code#8>'),
  signIn('judge 2: signs in', 'nia', L.P.judge, { email: 'nopanel@x.test', password: 'Judge-Pass-2' }),
  confirm('judge 2: an expired code', 'nia', 'judge', '123456'),
];

recordSteps({
  label: 'email',
  script: 'email.js',
  out: OUT,
  mongoPort: 27138,
  nodePort: 5125,
  db: 'twin_test_email_e2e',
  collections: ['admins', 'coaches', 'players', 'judges', 'accountrequests'],
  seed: seed(),
  steps: STEPS,
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
