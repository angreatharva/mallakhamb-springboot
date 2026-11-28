#!/usr/bin/env node
'use strict';
/**
 * Password-reset oracle (identity I6c, K73): Node's real server in production (contract/login.js's settings) answering
 * POST /api/auth/forgot-password, /verify-otp, /reset-password-otp and /reset-password-coach as the reset screens use
 * them: contract/reset.json.
 *
 * Codes go out by email only; browser-steps.js recovers each from its stored hash (`<otp#n>` in a request). Seeds add
 * a legacy plain code, an expired code, a player with no email, and two coach-approved resets (codes 424242, 535353).
 *
 *   node contract/reset.js [--check]
 */
const path = require('node:path');
const crypto = require('node:crypto');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'reset.json');
const sha = (s) => crypto.createHash('sha256').update(s).digest('hex');

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - 864e5), updatedAt: L.date(L.NOW - 864e5), __v: 0 };
  s.admins = s.admins.map((a) => {
    // a code issued before codes were hashed, still live; the account is also locked out
    if (a.email === 'lockme@x.test') return { ...a, resetPasswordToken: '654321', resetPasswordExpires: L.date(L.NOW + 5 * 60000), loginAttempts: 5, lockUntil: L.date(L.NOW + 6e5) };
    // a hashed code that has expired
    if (a.email === 'oldlock@x.test') return { ...a, resetPasswordToken: sha('111111'), resetPasswordExpires: L.date(L.NOW - 1000) };
    return a;
  });
  const player = (id, first, last, loginId, extra) => ({ _id: L.oid(id), firstName: first, lastName: last, loginId, gender: 'Male', password: L.hash('Player-Pass-9'), isActive: true, levelTeams: [], ...base, ...extra });
  s.players = [
    ...s.players,
    player('64a0000000000000000000d3', 'Nim', 'Mail', 'nim.mail.030310', { emailType: 'none' }),
    player('64a0000000000000000000d4', 'Ria', 'Reset', 'ria.reset.040410', { emailType: 'none' }),
    player('64a0000000000000000000d5', 'Vic', 'Void', 'vic.void.050510', { emailType: 'none' }),
    player('64a0000000000000000000d6', 'Ina', 'Gone', 'ina.gone.060610', { emailType: 'none', isActive: false }),
  ];
  const approved = (id, user, code, attempts) => ({
    _id: L.oid(id), kind: 'password-reset', userType: 'player', user: L.oid(user), status: 'approved', newEmail: null, newEmailType: null,
    codeHash: sha(code), codeExpiresAt: L.date(L.NOW + 36e5), attempts, verifiedAt: null,
    decidedBy: { user: L.oid('64a0000000000000000000c1'), userType: 'coach' }, decidedAt: L.date(L.NOW - 6e4),
    expiresAt: L.date(L.NOW + 36e5), ...base,
  });
  s.accountrequests = [
    approved('64d00000000000000000a001', '64a0000000000000000000d4', '424242', 0),
    approved('64d00000000000000000a002', '64a0000000000000000000d5', '535353', 4),
  ];
  return s;
}

const A = '/api/auth';
const step = (name, actor, p, body) => ({ name, actor, method: 'POST', path: p.startsWith('/') ? p : `${A}/${p}`, body });

const STEPS = [
  // ---- forgot-password: validation, then the same answer for every account
  step('forgot: no identifier', 'anon', 'forgot-password', {}),
  step('forgot: not an email or a Player ID', 'anon', 'forgot-password', { identifier: 'nobody' }),
  step('forgot: not text', 'anon', 'forgot-password', { identifier: 12345 }),
  step('forgot: bad email', 'anon', 'forgot-password', { identifier: 'a@b' }),
  step('forgot: bad user type', 'anon', 'forgot-password', { identifier: 'coach@x.test', userType: 'superadmin' }),
  step('forgot: unknown address', 'anon', 'forgot-password', { identifier: 'ghost@x.test' }),
  step('forgot: Player ID with another user type', 'anon', 'forgot-password', { identifier: 'pia.one.010110', userType: 'coach' }),
  // ---- a coach: code by email, wrong guesses, the reset, and the session ended
  step('coach: signs in', 'coach', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' }),
  step('forgot: coach, by email', 'anon', 'forgot-password', { identifier: ' Coach@X.test ', userType: 'coach' }),
  step('verify: code not numeric', 'anon', 'verify-otp', { identifier: 'coach@x.test', otp: '12a456', userType: 'coach' }),
  step('verify: code too short', 'anon', 'verify-otp', { identifier: 'coach@x.test', otp: '1234' }),
  step('verify: no code', 'anon', 'verify-otp', { identifier: 'coach@x.test' }),
  step('verify: coach, wrong code', 'anon', 'verify-otp', { identifier: 'coach@x.test', otp: '000000', userType: 'coach' }),
  step('verify: coach, right code', 'anon', 'verify-otp', { identifier: 'coach@x.test', otp: '<otp#2>', userType: 'coach' }),
  step('verify: right code, wrong account type', 'anon', 'verify-otp', { identifier: 'coach@x.test', otp: '<otp#2>', userType: 'judge' }),
  step('reset: weak password', 'anon', 'reset-password-otp', { identifier: 'coach@x.test', otp: '<otp#2>', password: 'weak', userType: 'coach' }),
  step('reset: no password', 'anon', 'reset-password-otp', { identifier: 'coach@x.test', otp: '<otp#2>', userType: 'coach' }),
  step('reset: coach, code', 'anon', 'reset-password-otp', { email: 'coach@x.test', otp: '<otp#2>', password: 'Coach-Reset-1', userType: 'coach' }),
  step('reset: the same code again', 'anon', 'reset-password-otp', { identifier: 'coach@x.test', otp: '<otp#2>', password: 'Coach-Reset-2', userType: 'coach' }),
  { name: 'coach: an access token from the same second as the reset still works', actor: 'coach', method: 'GET', path: '/api/auth/me/account', userType: 'coach' },
  step('coach: signs in with the new password', 'coach2', L.P.coach, { email: 'coach@x.test', password: 'Coach-Reset-1' }),
  // ---- a player by email: the first account that owns the address; guardian accounts are reminded of their IDs
  step('forgot: player, by email (guardian reminder too)', 'anon', 'forgot-password', { identifier: 'kid@x.test' }),
  step('forgot: player, by Player ID (a new code)', 'anon', 'forgot-password', { identifier: 'Pia.One.010110', userType: 'player' }),
  step('verify: the replaced code', 'anon', 'verify-otp', { identifier: 'pia.one.010110', otp: '<otp#3>' }),
  step('verify: player, wrong 1', 'anon', 'verify-otp', { identifier: 'pia.one.010110', otp: '000001' }),
  step('verify: player, wrong 2', 'anon', 'reset-password-otp', { identifier: 'pia.one.010110', otp: '000002', password: 'Player-Reset-1' }),
  step('verify: player, wrong 3', 'anon', 'verify-otp', { identifier: 'pia.one.010110', otp: '000003' }),
  step('verify: player, wrong 4 (with the replaced code, five: discarded)', 'anon', 'verify-otp', { identifier: 'pia.one.010110', otp: '000004' }),
  step('verify: no code left', 'anon', 'verify-otp', { identifier: 'pia.one.010110', otp: '000005' }),
  step('reset: the discarded code', 'anon', 'reset-password-otp', { identifier: 'pia.one.010110', otp: '<otp#4>', password: 'Player-Reset-1' }),
  // ---- a judge account
  step('forgot: judge', 'anon', 'forgot-password', { identifier: 'judge@x.test', userType: 'judge' }),
  step('reset: judge, code', 'anon', 'reset-password-otp', { identifier: 'judge@x.test', otp: '<otp#5>', password: 'Judge-Reset-1', userType: 'judge' }),
  step('judge: signs in with the new password', 'judge', L.P.judge, { email: 'judge@x.test', password: 'Judge-Reset-1' }),
  // ---- an admin: a legacy plain code, and the reset ends a lockout; an expired code
  step('reset: admin, legacy plain code', 'anon', 'reset-password-otp', { identifier: 'lockme@x.test', otp: '654321', password: 'Lock-Reset-1' }),
  step('admin: signs in after the lockout', 'admin', L.P.admin, { email: 'lockme@x.test', password: 'Lock-Reset-1' }),
  step('reset: admin, expired code', 'anon', 'reset-password-otp', { identifier: 'oldlock@x.test', otp: '111111', password: 'Old-Reset-1', userType: 'admin' }),
  step('verify: no code issued', 'anon', 'verify-otp', { identifier: 'super@x.test', otp: '123456', userType: 'admin' }),
  step('verify: unknown account', 'anon', 'verify-otp', { identifier: 'ghost@x.test', otp: '123456' }),
  // ---- players with no email: the coach's request, then the coach's code
  step('forgot: no-email player opens a coach request', 'anon', 'forgot-password', { identifier: 'nim.mail.030310' }),
  step('forgot: asked again, the request stays', 'anon', 'forgot-password', { identifier: 'nim.mail.030310', userType: 'player' }),
  step('forgot: inactive no-email player', 'anon', 'forgot-password', { identifier: 'ina.gone.060610' }),
  step('forgot: an approved reset is left as it is', 'anon', 'forgot-password', { identifier: 'ria.reset.040410' }),
  step('coach code: not six digits', 'anon', 'reset-password-coach', { identifier: 'ria.reset.040410', code: '4242', password: 'Ria-Reset-1' }),
  step('coach code: weak password', 'anon', 'reset-password-coach', { identifier: 'ria.reset.040410', code: '424242', password: 'short' }),
  step('coach code: an email', 'anon', 'reset-password-coach', { identifier: 'kid@x.test', code: '424242', password: 'Ria-Reset-1' }),
  step('coach code: no request', 'anon', 'reset-password-coach', { identifier: 'nim.mail.030310', code: '424242', password: 'Ria-Reset-1' }),
  step('coach code: wrong code', 'anon', 'reset-password-coach', { identifier: 'ria.reset.040410', code: '000000', password: 'Ria-Reset-1' }),
  step('coach code: right code', 'anon', 'reset-password-coach', { identifier: ' Ria.Reset.040410 ', code: ' 424242 ', password: 'Ria-Reset-1' }),
  step('coach code: used again', 'anon', 'reset-password-coach', { identifier: 'ria.reset.040410', code: '424242', password: 'Ria-Reset-2' }),
  step('player: signs in with the coach-code password', 'ria', L.P.player, { identifier: 'ria.reset.040410', password: 'Ria-Reset-1' }),
  step('coach code: fifth wrong code voids it', 'anon', 'reset-password-coach', { identifier: 'vic.void.050510', code: '000000', password: 'Vic-Reset-1' }),
  step('coach code: the voided code', 'anon', 'reset-password-coach', { identifier: 'vic.void.050510', code: '535353', password: 'Vic-Reset-1' }),
];

recordSteps({
  label: 'reset',
  script: 'reset.js',
  out: OUT,
  mongoPort: 27136,
  nodePort: 5124,
  db: 'twin_test_reset_e2e',
  collections: ['admins', 'coaches', 'players', 'judges', 'refreshtokens', 'sessionrevocations', 'accountrequests'],
  seed: seed(),
  steps: STEPS,
  // the OTP email and the Player ID reminder start in the background
  settle: (s) => (/forgot-password$|reset-password|logout$/.test(s.path) ? 200 : 0),
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
