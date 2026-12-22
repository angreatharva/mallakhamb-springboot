#!/usr/bin/env node
'use strict';
/**
 * Password Help Desk oracle (sync decb4c0, batch 2): Node's real server in production (contract/login.js's settings)
 * answering GET /helpdesk/requests, GET /helpdesk/accounts, POST /helpdesk/accounts/:type/:accountId/code,
 * /temporary-password, /email and PUT /helpdesk/email-settings under /api/admin and /api/superadmin: the reset-request
 * list (codes shown once per admin and recorded in History, the 30-an-hour cap, expired rows swept), the search, a new
 * code made without email, a temporary password, an email change, the email limit; who may reach which account (an
 * Admin: the meets she runs; the Super Admin: everyone but the owner), the validators and the refusals:
 * contract/helpdesk.json.
 *
 * The seeded reset codes are encrypted here with fixed IVs (data-encryption.util.js's AES-256-GCM under the twin run's
 * JWT secret), so the recording does not change from run to run.
 *
 *   node contract/helpdesk.js [--check]
 */
const path = require('node:path');
const crypto = require('node:crypto');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'helpdesk.json');
const DAY = 864e5;
const HOUR = 36e5;
const JWT_SECRET = 'twinrun-only-not-a-secret-0123456789abcdef0123456789abcdef'; // twinrun/node-server.js TWIN_SETTINGS

const mid = (n) => `64e0000000000000000000f${n}`;
const aid = (n) => `64a0000000000000000000a${n}`;
const cid = (n) => `64a0000000000000000000c${n}`;
const pid = (n) => `64a0000000000000000000d${n}`;
const jid = (n) => `64a0000000000000000000b${n}`;
const tid = (n) => `64f0000000000000000000f${n}`;
const rid = (n) => `64b00000000000000000${String(n).padStart(4, '0')}`;

/** data-encryption.util.js encrypt() with a fixed IV: the key is HKDF-SHA256 of the JWT secret. */
function enc(code, n) {
  const key = Buffer.from(crypto.hkdfSync('sha256', JWT_SECRET, Buffer.alloc(0), 'mallakhamb:data-encryption:v1', 32));
  const iv = Buffer.alloc(12);
  iv.writeUInt32BE(n, 8);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const body = Buffer.concat([cipher.update(String(code), 'utf8'), cipher.final()]);
  return ['v1', iv.toString('base64'), cipher.getAuthTag().toString('base64'), body.toString('base64')].join(':');
}

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  const A = (a) => ({ ...a, ...at(DAY) });
  s.admins = [
    A({ _id: L.oid(aid(1)), name: 'Ada Admin', email: 'admin@x.io', password: L.hash('Admin-Pass-1'), role: 'admin', isActive: true, competitions: [L.oid(mid(1)), L.oid(mid(3))] }),
    A({ _id: L.oid(aid(2)), name: 'Sam Super', email: 'super@x.test', password: L.hash('Super-Pass-1'), role: 'superadmin', isActive: true, competitions: [] }),
    A({ _id: L.oid(aid(4)), name: 'Lou Locked', email: 'lou@x.io', password: L.hash('Lock-Pass-1'), role: 'admin', isActive: true, competitions: [] }),
    A({ _id: L.oid(aid(6)), name: 'Bo Admin', email: 'bo@x.io', password: L.hash('Admin-Pass-2'), role: 'admin', isActive: true, competitions: [L.oid(mid(2))] }),
  ];
  const coach = (n, first, last, email, extra = {}) => ({ _id: L.oid(cid(n)), firstName: first, lastName: last, email, phone: '9000000002', password: L.hash('Coach-Pass-1'), isActive: true, ...at(DAY), ...extra });
  s.coaches = [
    coach(1, 'Cy', 'Coach', 'cy@x.io'),
    coach(2, 'Bea', 'Bell', 'bea@x.io'),
    coach(3, 'Al', 'Ant', 'al@x.io'),
    coach(4, 'Dee', 'Dull', 'dee@x.test'),
    coach(5, 'Eli', 'East', 'eli@x.io'),
  ];
  const player = (n, first, last, loginId, extra) => ({ _id: L.oid(pid(n)), firstName: first, lastName: last, loginId, gender: 'Female', dateOfBirth: L.date(Date.UTC(2011, 0, 1)), password: L.hash('Player-Pass-1'), isActive: true, levelTeams: [], emailType: 'self', ...at(DAY), ...extra });
  s.players = [
    player(1, 'Pia', 'One', 'pia.one.010110', { email: 'pia@x.io' }),
    player(2, 'Pat', 'Two', 'pat.two.020210', { email: 'pia@x.io', emailType: 'guardian', gender: 'Male' }),
    player(3, 'Quin', 'Three', 'quin.three.030310', { email: 'quin@x.io' }),
    player(4, 'Zed', 'Four', 'zed.four.040410', { email: 'zed@x.io' }),
    player(5, 'Nim', 'Five', 'nim.five.050510', { emailType: 'none' }),
  ];
  const judge = (n, first, last, email) => ({ _id: L.oid(jid(n)), firstName: first, lastName: last, email, password: L.hash('Judge-Pass-1'), isActive: true, ...at(DAY) });
  s.judges = [judge(1, 'Jo', 'Judge', 'jo@x.io'), judge(2, 'Nia', 'Nine', 'nia@x.io'), judge(5, 'Del', 'Eted', 'del@x.io')];
  const seat = (n, judgeNo, account, meet) => ({ _id: L.oid(`64e0000000000000000000e${n}`), judgeAccount: L.oid(jid(account)), competition: L.oid(mid(meet)), gender: 'Male', ageGroup: 'Under14', judgeNo, judgeType: `Judge ${judgeNo}`, isActive: true, ...at(DAY) });
  s.judgeassignments = [seat(1, 1, 1, 1), seat(2, 1, 2, 2), seat(3, 2, 5, 3)];
  const meet = (n, name, teams, extra = {}) => ({ _id: L.oid(mid(n)), name, level: 'state', place: 'Pune', year: 2026, startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY),
    status: 'upcoming', ageGroups: [], customAgeGroups: [], registeredTeams: teams, isDeleted: false, ...at(DAY), ...extra });
  const reg = (team, c, players) => ({ team: L.oid(tid(team)), coach: L.oid(cid(c)), players: players.map((p) => ({ player: L.oid(pid(p)) })), isActive: true });
  s.competitions = [
    meet(1, 'State Meet', [reg(1, 1, [1, 5])]),
    meet(2, 'District Meet', [reg(2, 2, [3])]),
    meet(3, 'Gone Meet', [reg(3, 4, [4])], { isDeleted: true }),
  ];
  s.teams = [
    { _id: L.oid(tid(1)), name: 'Tigers', coach: L.oid(cid(1)), coCoaches: [L.oid(cid(3))], isActive: true, ...at(DAY) },
    { _id: L.oid(tid(2)), name: 'Lions', coach: L.oid(cid(2)), coCoaches: [], isActive: true, ...at(DAY) },
    { _id: L.oid(tid(3)), name: 'Cubs', coach: L.oid(cid(4)), coCoaches: [], isActive: true, ...at(DAY) },
  ];

  // ---- the reset-request log
  let n = 0;
  const row = (kind, accountType, account, name, login, extra = {}) => {
    n += 1;
    return { _id: L.oid(rid(n)), kind, accountType, account: L.oid(account), accountRole: accountType === 'admin' ? 'admin' : null, name, login, sentTo: login,
      requestedAt: L.date(L.NOW - HOUR), expiresAt: L.date(L.NOW + 10 * 60000), codeEncrypted: null, delivery: 'sent', source: 'self', issuedBy: null,
      usedAt: null, closedAt: null, closedReason: null, revealedBy: [], __v: 0, ...extra };
  };
  const code = (c) => ({ codeEncrypted: enc(c, n + 1) });
  const ago = (ms) => L.date(L.NOW - ms);
  s.passwordresetrequests = [
    row('password_reset', 'coach', cid(1), 'Cy Coach', 'cy@x.io', { ...code('111111'), requestedAt: ago(50 * 60000) }),
    row('password_reset', 'player', pid(1), 'Pia One', 'pia.one.010110', { ...code('222222'), delivery: 'failed', requestedAt: ago(40 * 60000) }),
    row('password_reset', 'player', pid(3), 'Quin Three', 'quin.three.030310', { ...code('333333'), delivery: 'held_quota', requestedAt: ago(30 * 60000) }),
    row('password_reset', 'coach', cid(2), 'Bea Bell', 'bea@x.io', { ...code('444444'), requestedAt: ago(20 * 60000) }),
    row('password_reset', 'judge', jid(1), 'Jo Judge', 'jo@x.io', { delivery: 'no_email', requestedAt: ago(15 * 60000) }),
    // past its expiry but still open: the list closes it as expired and wipes the copy
    row('password_reset', 'coach', cid(3), 'Al Ant', 'al@x.io', { ...code('555555'), requestedAt: ago(2 * HOUR), expiresAt: ago(HOUR) }),
    // used long ago: outside the 24 h window
    row('password_reset', 'player', pid(2), 'Pat Two', 'pat.two.020210', { requestedAt: ago(3 * DAY), expiresAt: ago(3 * DAY - 6e5), closedAt: ago(3 * DAY), closedReason: 'used', usedAt: ago(3 * DAY) }),
    // the owner's own request: never shown to anyone
    row('password_reset', 'admin', aid(2), 'Sam Super', 'super@x.test', { ...code('666666'), accountRole: 'superadmin' }),
    // an email-change code, and a code the admin was already shown
    row('email_change', 'player', pid(1), 'Pia One', 'pia.one.010110', { ...code('777777'), sentTo: 'new@x.io', requestedAt: ago(10 * 60000) }),
    row('password_reset', 'player', pid(5), 'Nim Five', 'nim.five.050510', { sentTo: null, delivery: 'no_email', requestedAt: ago(5 * 60000) }),
    row('password_reset', 'judge', jid(5), 'Del Eted', 'del@x.io', { ...code('888888'), requestedAt: ago(25 * 60000) }),
    row('password_reset', 'player', pid(4), 'Zed Four', 'zed@x.io', { ...code('999999'), requestedAt: ago(35 * 60000), revealedBy: [{ admin: L.oid(aid(1)), name: 'Ada Admin', at: ago(34 * 60000) }] }),
  ];
  // Bo has been shown 29 codes in the last hour: she may be shown one more
  for (let i = 0; i < 29; i += 1) {
    s.passwordresetrequests.push(row('password_reset', 'player', pid(3), 'Quin Three', 'quin.three.030310', {
      requestedAt: ago(3 * DAY), expiresAt: ago(3 * DAY - 6e5), closedAt: ago(3 * DAY), closedReason: 'expired',
      revealedBy: [{ admin: L.oid(aid(6)), name: 'Bo Admin', at: ago(10 * 60000) }],
    }));
  }

  // ---- the email ledger
  const send = (kind, outcome, ms, i) => ({ _id: L.oid(`64c000000000000000${String(i).padStart(6, '0')}`), at: L.date(L.NOW - ms), kind, account: 'main', competition: null, outcome });
  s.emailsendlogs = [
    send('password_reset', 'sent', 30 * 60000, 1),
    send('password_reset', 'sent', 25 * 60000, 2),
    send('player_id', 'sent', 90 * 60000, 3),
    send('certificates', 'reserved', 3 * HOUR, 4),
    send('level_team', 'failed', 5 * HOUR, 5),
    send('password_changed', 'refused_quota', 6 * HOUR, 6),
    send('password_reset', 'sent', 30 * HOUR, 7),
  ];
  s.emailsettings = [{ _id: 'main', dailyLimit: 300, reserve: 50, quotaExhaustedUntil: null, reservingUntil: null, reservingBy: null, updatedAt: null, updatedBy: null }];
  return s;
}

const step = (actor, userType) => (name, method, p, body) => ({ name, actor, method, path: p, userType, ...(body !== undefined ? { body } : {}) });
const ad = step('admin', 'admin');
const bo = step('bo', 'admin');
const su = step('super', 'superadmin');
const A = '/api/admin/helpdesk';
const S = '/api/superadmin/helpdesk';
const acct = (base, type, id, what) => `${base}/accounts/${type}/${id}/${what}`;
const R = 'Locked out of the app';

const STEPS = [
  { name: 'super admin: signs in', actor: 'super', method: 'POST', path: L.P.superadmin, body: { email: 'super@x.test', password: 'Super-Pass-1' } },
  { name: 'admin: signs in', actor: 'admin', method: 'POST', path: L.P.admin, body: { email: 'admin@x.io', password: 'Admin-Pass-1' } },
  { name: 'admin Bo: signs in', actor: 'bo', method: 'POST', path: L.P.admin, body: { email: 'bo@x.io', password: 'Admin-Pass-2' } },
  { name: 'coach: signs in', actor: 'coach', method: 'POST', path: L.P.coach, body: { email: 'cy@x.io', password: 'Coach-Pass-1' } },
  // ---- the request list
  ad('admin: the list (codes shown and recorded; the expired row is swept)', 'GET', `${A}/requests`),
  ad('admin: the list again (nothing new recorded)', 'GET', `${A}/requests`),
  bo('Bo: the list (one more code, then the hourly cap)', 'GET', `${A}/requests`),
  bo('Bo: the list again', 'GET', `${A}/requests`),
  su('super: the list', 'GET', `${S}/requests`),
  su('super: the list at the admin door', 'GET', `${A}/requests`),
  { name: 'coach: the list refused', actor: 'coach', method: 'GET', path: `${A}/requests`, userType: 'coach' },
  { name: 'coach: the owner list refused', actor: 'coach', method: 'GET', path: `${S}/requests`, userType: 'coach' },
  { name: 'signed out: the list refused', actor: 'anon', method: 'GET', path: `${A}/requests` },
  ad('admin: the owner list refused', 'GET', `${S}/requests`),
  // ---- search
  ad('search: no query', 'GET', `${A}/accounts`),
  ad('search: one character', 'GET', `${A}/accounts?q=a`),
  ad('search: spaces only', 'GET', `${A}/accounts?q=%20%20%20`),
  ad('search: an unknown type', 'GET', `${A}/accounts?q=pia&type=bogus`),
  ad('search: too long', 'GET', `${A}/accounts?q=${'x'.repeat(61)}`),
  ad('search: a first name', 'GET', `${A}/accounts?q=pia`),
  ad('search: a player outside the meets', 'GET', `${A}/accounts?q=pat`),
  ad('search: first and last name', 'GET', `${A}/accounts?q=cy%20coach`),
  ad('search: an address in capitals', 'GET', `${A}/accounts?q=X.IO`),
  ad('search: a Player ID', 'GET', `${A}/accounts?q=pia.one`),
  ad('search: coaches only', 'GET', `${A}/accounts?q=a&type=coach`),
  ad('search: coaches only, two letters', 'GET', `${A}/accounts?q=al&type=coach`),
  ad('search: admins are out of reach', 'GET', `${A}/accounts?q=ada&type=admin`),
  ad('search: an empty type', 'GET', `${A}/accounts?q=judge&type=`),
  ad('search: a judge in a meet', 'GET', `${A}/accounts?q=jo&type=judge`),
  bo('Bo: search', 'GET', `${A}/accounts?q=quin`),
  su('super: search admins', 'GET', `${S}/accounts?q=ad&type=admin`),
  su('super: search everyone', 'GET', `${S}/accounts?q=co`),
  su('super: search by address', 'GET', `${S}/accounts?q=x.io`),
  su('super: search the owner', 'GET', `${S}/accounts?q=sam`),
  { name: 'coach: search refused', actor: 'coach', method: 'GET', path: `${A}/accounts?q=pia`, userType: 'coach' },
  // ---- a new code, not emailed
  bo('Bo code: an unknown account type', 'POST', acct(A, 'bogus', cid(1), 'code')),
  bo('Bo code: not an id', 'POST', acct(A, 'coach', 'nope', 'code')),
  ad('code: no such coach', 'POST', acct(A, 'coach', '64a00000000000000000c0ff', 'code')),
  ad('code: a coach outside the meets', 'POST', acct(A, 'coach', cid(5), 'code')),
  ad('code: a coach of another meet', 'POST', acct(A, 'coach', cid(2), 'code')),
  ad('code: an admin', 'POST', acct(A, 'admin', aid(4), 'code')),
  ad('code: a player of a deleted meet', 'POST', acct(A, 'player', pid(4), 'code')),
  ad('code: a coach', 'POST', acct(A, 'coach', cid(1), 'code')),
  ad('code: a co-coach', 'POST', acct(A, 'coach', cid(3), 'code')),
  ad('code: a player with no email', 'POST', acct(A, 'player', pid(5), 'code')),
  ad('code: a judge', 'POST', acct(A, 'judge', jid(1), 'code')),
  ad('admin: the list after (the new codes, the old one superseded)', 'GET', `${A}/requests`),
  { name: 'coach: signs in again', actor: 'coach2', method: 'POST', path: L.P.coach, body: { email: 'cy@x.io', password: 'Coach-Pass-1' } },
  { name: 'reset: the coach uses the desk code', actor: 'anon', method: 'POST', path: '/api/auth/reset-password-otp', body: { identifier: 'cy@x.io', otp: '<otp#1>', password: 'Coach-Reset-1', userType: 'coach' } },
  ad('admin: the list after the reset (the code is spent)', 'GET', `${A}/requests`),
  su('super code: the owner', 'POST', acct(S, 'admin', aid(2), 'code')),
  su('super code: an admin', 'POST', acct(S, 'admin', aid(4), 'code')),
  su('super code: a player in no meet', 'POST', acct(S, 'player', pid(2), 'code')),
  su('super code: a judge', 'POST', acct(S, 'judge', jid(5), 'code')),
  { name: 'coach: a code refused', actor: 'coach', method: 'POST', path: acct(A, 'coach', cid(1), 'code'), userType: 'coach' },
  { name: 'signed out: a code refused', actor: 'anon', method: 'POST', path: acct(A, 'coach', cid(1), 'code') },
  // ---- a temporary password
  bo('Bo temp: no reason', 'POST', acct(A, 'player', pid(1), 'temporary-password'), {}),
  bo('Bo temp: a short reason', 'POST', acct(A, 'player', pid(1), 'temporary-password'), { reason: 'no' }),
  bo('Bo temp: a reason that is not text', 'POST', acct(A, 'player', pid(1), 'temporary-password'), { reason: 12345 }),
  bo('Bo temp: a bad id and a bad type', 'POST', acct(A, 'bogus', 'nope', 'temporary-password'), { reason: R }),
  ad('temp: a player outside the meets', 'POST', acct(A, 'player', pid(2), 'temporary-password'), { reason: R }),
  ad('temp: no such player', 'POST', acct(A, 'player', '64a00000000000000000d0ff', 'temporary-password'), { reason: R }),
  ad('temp: a player', 'POST', acct(A, 'player', pid(1), 'temporary-password'), { reason: `  ${R}  ` }),
  ad('temp: a player with no email', 'POST', acct(A, 'player', pid(5), 'temporary-password'), { reason: R }),
  ad('temp: a judge', 'POST', acct(A, 'judge', jid(1), 'temporary-password'), { reason: R }),
  ad('temp: an admin', 'POST', acct(A, 'admin', aid(4), 'temporary-password'), { reason: R }),
  su('super temp: a coach', 'POST', acct(S, 'coach', cid(2), 'temporary-password'), { reason: R }),
  { name: 'coach 2: the old password no longer works', actor: 'co2', method: 'POST', path: L.P.coach, body: { email: 'bea@x.io', password: 'Coach-Pass-1' } },
  su('super temp: the owner', 'POST', acct(S, 'admin', aid(2), 'temporary-password'), { reason: R }),
  su('super temp: an admin', 'POST', acct(S, 'admin', aid(4), 'temporary-password'), { reason: R }),
  su('super temp: an address Mongoose refuses (F43)', 'POST', acct(S, 'coach', cid(4), 'temporary-password'), { reason: R }),
  // ---- an email change
  bo('Bo email: no address', 'POST', acct(A, 'player', pid(1), 'email'), { reason: R }),
  bo('Bo email: not an address', 'POST', acct(A, 'player', pid(1), 'email'), { email: 'pia', reason: R }),
  bo('Bo email: too long', 'POST', acct(A, 'player', pid(1), 'email'), { email: `${'a'.repeat(250)}@x.io`, reason: R }),
  bo('Bo email: not text', 'POST', acct(A, 'player', pid(1), 'email'), { email: 5, reason: R }),
  bo('Bo email: an unknown email type', 'POST', acct(A, 'player', pid(1), 'email'), { email: 'p@x.io', emailType: 'both', reason: R }),
  bo('Bo email: no reason', 'POST', acct(A, 'player', pid(1), 'email'), { email: 'p@x.io' }),
  bo('Bo email: an admin account', 'POST', acct(A, 'admin', aid(4), 'email'), { email: 'p@x.io', reason: R }),
  ad('email: a player outside the meets', 'POST', acct(A, 'player', pid(2), 'email'), { email: 'p@x.io', reason: R }),
  ad('email: the same address', 'POST', acct(A, 'player', pid(1), 'email'), { email: ' PIA@x.io ', reason: R }),
  ad('email: a player, new address', 'POST', acct(A, 'player', pid(1), 'email'), { email: ' New.Pia@X.io ', reason: R }),
  ad('email: the same address, as a guardian', 'POST', acct(A, 'player', pid(1), 'email'), { email: 'new.pia@x.io', emailType: 'guardian', reason: R }),
  ad('email: a player with no email', 'POST', acct(A, 'player', pid(5), 'email'), { email: 'nim@x.io', reason: R }),
  ad('email: a coach', 'POST', acct(A, 'coach', cid(1), 'email'), { email: 'cy.new@x.io', emailType: 'guardian', reason: R }),
  ad('email: an address another coach has', 'POST', acct(A, 'coach', cid(3), 'email'), { email: 'cy.new@x.io', reason: R }),
  ad('email: a judge', 'POST', acct(A, 'judge', jid(1), 'email'), { email: 'jo.new@x.io', reason: R }),
  su('super email: a player in no meet', 'POST', acct(S, 'player', pid(2), 'email'), { email: 'pat@x.io', emailType: 'self', reason: R }),
  su('super email: an admin account', 'POST', acct(S, 'admin', aid(4), 'email'), { email: 'p@x.io', reason: R }),
  bo('Bo email: a coach in her meet', 'POST', acct(A, 'coach', cid(2), 'email'), { email: 'bea.new@x.io', reason: R }),
  // ---- the email limit
  su('limit: no reason', 'PUT', `${S}/email-settings`, { dailyLimit: 400, reserve: 40 }),
  su('limit: nothing', 'PUT', `${S}/email-settings`, {}),
  su('limit: not whole numbers', 'PUT', `${S}/email-settings`, { dailyLimit: 'many', reserve: 1.5, reason: R }),
  su('limit: out of range', 'PUT', `${S}/email-settings`, { dailyLimit: 100001, reserve: -1, reason: R }),
  su('limit: a reserve as large as the limit', 'PUT', `${S}/email-settings`, { dailyLimit: 50, reserve: 50, reason: R }),
  su('limit: saved', 'PUT', `${S}/email-settings`, { dailyLimit: '400', reserve: 40, reason: R }),
  su('limit: the list shows it', 'GET', `${S}/requests`),
  ad('limit: the admin door has no such route', 'PUT', `${A}/email-settings`, { dailyLimit: 400, reserve: 40, reason: R }),
  ad('limit: refused for an admin', 'PUT', `${S}/email-settings`, { dailyLimit: 400, reserve: 40, reason: R }),
  { name: 'coach: the limit refused', actor: 'coach', method: 'PUT', path: `${S}/email-settings`, userType: 'coach', body: { dailyLimit: 400, reserve: 40, reason: R } },
];

recordSteps({
  label: 'helpdesk',
  script: 'helpdesk.js',
  out: OUT,
  mongoPort: 27223,
  nodePort: 5196,
  db: 'twin_test_helpdesk_e2e',
  // passwordresetrequests before auditlogs: the masker names a request's id where it is a document's _id first
  collections: ['admins', 'coaches', 'players', 'judges', 'passwordresetrequests', 'auditlogs', 'refreshtokens', 'sessionrevocations', 'emailsendlogs', 'emailsettings', 'e2e_outbox'],
  seed: seed(),
  // the banner's per-kind count is a $group: mongod answers its keys in an order it does not fix
  steps: STEPS.map((s) => (/requests$|email-settings$/.test(s.path) ? { ...s, sortKeys: ['byKind'] } : s)),
  settle: (s) => (s.method !== 'GET' || /requests$/.test(s.path) ? 250 : 0),
  recordIndexes: true,
  unorderedDocs: ['emailsendlogs', 'auditlogs'],
  nodeEnv: { EMAIL_CAPTURE: 'true' },
}).catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
