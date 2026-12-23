#!/usr/bin/env node
'use strict';
/**
 * Security oracle (04-TESTING.md section 9): the scenarios of Server/tests/security/ that no other oracle already
 * pins (engineering/SECURITY-PARITY.md maps each Node test), against Node's real server in production
 * (contract/login.js's settings): contract/security.json with account lockout off (D6), and
 * contract/security-lockout.json with ACCOUNT_RATE_LIMIT_ENABLED=true.
 *
 *   node contract/security.js [--check]
 */
const path = require('node:path');
const { TWIN_SETTINGS } = require('../twinrun/node-server');
const { requireServer } = require('../lib/server');
const { recordSteps } = require('./browser-steps');
const { startRazorpayFake } = require('./razorpay-fake');
const crypto = require('node:crypto');
const L = require('./login');

const OUT = (name) => path.join(__dirname, '..', '..', '..', 'contract', name);
const COMP = '64c000000000000000000009'; // the admin's meet in login.js
const ENDED = '64c0000000000000000000e9';
const OTHER = '64c0000000000000000000cb'; // State Open: the admin is not assigned to it
const DAY = 864e5;
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000dd0${n}`;
const JO = '64a0000000000000000000b1';
const NIA = '64a0000000000000000000b2';
const SCORE_ENDED = '64d0000000000000000000e1';
const KEY_ID = 'rzp_test_twinrun';
const KEY_SECRET = 'twinrun-only-not-a-secret-rzp';
const FAKE_PORT = 5233;

const at = () => ({ createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 });

/** An access token from a minute before the frozen clock, as TokenService signs (see contract/session.js). */
const oldToken = (userId, userType) => requireServer('node_modules/jsonwebtoken').sign(
  { userId, userType, auth_time: L.NOW / 1000 - 60, iat: L.NOW / 1000 - 60 }, TWIN_SETTINGS.JWT_SECRET, { expiresIn: '1d' },
);

function seed() {
  const s = L.accounts();
  s.admins[0].competitions.push(L.oid(ENDED));
  s.coaches.push({ _id: L.oid(C(2)), firstName: 'Dee', lastName: 'Coach', email: 'c2@x.test', phone: '9000000002', password: L.hash('Coach-Pass-1'), isActive: true, ...at() });
  s.players.push({ _id: L.oid(P(1)), firstName: 'Asha', lastName: 'Rao', loginId: 'asha.rao.030214', email: 'minor@x.test', password: L.hash('Player-Pass-1'), gender: 'Male', dateOfBirth: L.date(Date.parse('2014-02-03T00:00:00Z')), team: L.oid(T(1)), isActive: true, levelTeams: [], ...at() });
  s.teams = [1, 2].map((n) => ({ _id: L.oid(T(n)), name: ['', 'Tigers', 'Hawks'][n], coach: L.oid(C(n)), coCoaches: [], isActive: true, ...at() }));
  s.judges.push({ _id: L.oid('64a0000000000000000000b6'), firstName: 'Fay', lastName: 'Free', email: 'free@x.test', password: L.hash('Judge-Pass-6'), isActive: true, ...at() });
  const entry = (n) => ({ _id: L.oid(`64b00000000000000000b00${n}`), team: L.oid(T(n)), coach: L.oid(C(n)), isActive: true, isSubmitted: false, paymentStatus: 'pending', players: n === 2 ? [{ player: L.oid(P(1)), gender: 'Male', ageGroup: 'Under14' }] : [] });
  const meet = (id, name, over) => ({
    _id: L.oid(id), name, level: 'district', place: 'Pune', year: 2026, status: 'ongoing', startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY),
    competitionTypes: ['competition_1', 'competition_2'], playerFee: 300, legacyFinals: true, admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, registeredTeams: [], ...at(), ...over,
  });
  s.competitions = s.competitions.filter((c) => c._id.$oid !== OTHER);
  s.competitions.push(
    meet(COMP, 'Home Meet', { registeredTeams: [entry(2)] }),
    meet(OTHER, 'Other Meet', { registeredTeams: [entry(2)] }),
    meet(ENDED, 'Old Meet', { startDate: L.date(L.NOW - 8 * DAY), endDate: L.date(L.NOW - 7 * DAY), status: 'completed' }),
  );
  const seat = (n, account, competition, judgeType, judgeNo, gender = 'Male', ageGroup = 'Under14') => ({
    _id: L.oid(`64e00000000000000000ac0${n}`), judgeAccount: L.oid(account), competition: L.oid(competition), competitionTypes: ['competition_1', 'competition_2'],
    gender, ageGroup, apparatus: 'Pole Mallakhamb', judgeNo, judgeType, isActive: true, ...at(),
  });
  s.judgeassignments.push(
    seat(1, JO, COMP, 'Senior Judge', 1), seat(2, NIA, COMP, 'Judge 1', 2), seat(3, NIA, COMP, 'Judge 3', 4, 'Female', 'Under16'), seat(4, JO, ENDED, 'Senior Judge', 1),
  );
  s.scores = [{ _id: L.oid(SCORE_ENDED), competition: L.oid(ENDED), gender: 'Male', ageGroup: 'Under14', competitionType: 'Competition I', teamId: L.oid(T(1)), playerScores: [], isLocked: true, lockedApparatus: [], ...at() }];
  s.transactions = [{ _id: L.oid('64e000000000000000000001'), source: 'coach', type: 'team_submission', amount: 725, competition: L.oid(COMP), team: L.oid(T(1)), coach: L.oid(C(1)), paymentStatus: 'completed', description: 'Recorded already', metadata: { razorpay_payment_id: 'pay_used' }, isDeleted: false, ...at() }];
  s.sessionrevocations = [{ _id: C(2), revokedAt: L.date(L.NOW - 30e3), expiresAt: L.date(L.NOW + 6 * DAY) }];
  // a reset code waiting: no listing may carry it
  s.coaches[0].resetPasswordToken = 'f'.repeat(64);
  return s;
}

const req = (actor, userType) => (name, method, p, body, extra = {}) => ({ name, actor, method, path: p, ...(userType ? { userType } : {}), ...(body === undefined ? {} : { body }), ...extra });
const anon = req('anon');
const admin = req('admin', 'admin');
const sup = req('super', 'superadmin');
const jo = req('jo', 'judge');
const nia = req('nia', 'judge');
const fay = req('fay', 'judge');
const dee = req('dee', 'coach');
const signIn = (actor, role, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: L.P[role], body: { email, password } });
const bearer = (token) => ({ sendHeaders: { Authorization: `Bearer ${token}` } });
const sign = (order, payment) => crypto.createHmac('sha256', KEY_SECRET).update(`${order}|${payment}`).digest('hex');
const paid = (order, payment) => ({ razorpay_order_id: order, razorpay_payment_id: payment, razorpay_signature: sign(order, payment) });

const marks = { difficulty: { total: 2 }, combination: { total: 1.6 }, execution: 3, bonus: 0 };
const slip = (extra = {}) => ({ competition: COMP, teamId: T(1), gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1', playerId: P(1), playerName: 'Asha Rao', apparatus: 'Pole Mallakhamb', score: 6.6, breakdown: marks, ...extra });
const noType = slip({ teamId: T(2) });
delete noType.competitionType;
const ROOM = 'scoring_Male_Under14_competition_1';

const STEPS = [
  // ---- nobody signed in
  ...[['GET', 'me/account'], ['PUT', 'me'], ['PUT', 'me/password'], ['POST', 'me/email'], ['POST', 'me/email/confirm'], ['DELETE', 'me/email']]
    .map(([m, p]) => anon(`anon: ${m} /api/auth/${p}`, m, `/api/auth/${p}`, m === 'GET' ? undefined : {})),
  anon('anon: a forged bearer on /me', 'GET', '/api/auth/me', undefined, bearer('forged')),
  anon('anon: a team detail', 'GET', `/api/teams/${T(1)}`),
  anon('anon: the judge list', 'GET', `/api/public/judges?competitionId=${COMP}`),
  anon('anon: a score', 'POST', '/api/public/save-score', slip()),
  anon('anon: a Senior Judge Final Submit', 'POST', '/api/public/save-score', slip({ judgeType: 'Senior Judge', score: 10, isFinalSubmit: true })),
  anon('anon: a score with a forged bearer', 'POST', '/api/public/save-score', slip(), bearer('forged')),
  anon('anon: the URL-token reset is gone', 'POST', '/api/auth/reset-password/123456', { password: 'Whatever-1' }),
  // ---- sessions
  anon('a logout stored by an earlier process still refuses the token', 'GET', '/api/auth/me', undefined, bearer(oldToken(C(2), 'coach'))),
  anon('another user of the same minute is not logged out', 'GET', '/api/auth/me', undefined, bearer(oldToken(C(1), 'coach'))),
  signIn('lou', 'admin', 'lockme@x.test', 'Lock-Pass-1'),
  req('lou', 'admin')('set-competition: an admin with no assignments', 'POST', '/api/auth/set-competition', { competitionId: COMP }),
  // ---- the Super Admin's session on cookies alone
  { ...signIn('super', 'superadmin', 'super@x.test', 'Super-Pass-1'), userType: 'superadmin' },
  sup('super: refresh', 'POST', '/api/auth/refresh'),
  sup('super: admins after a refresh', 'GET', '/api/superadmin/admins'),
  sup('super: refresh again', 'POST', '/api/auth/refresh'),
  sup('super: competitions after two refreshes', 'GET', '/api/superadmin/competitions'),
  sup('super: the coach list carries no reset code', 'GET', '/api/superadmin/coaches'),
  sup('super: the owner cannot be demoted', 'PUT', '/api/superadmin/admins/64a0000000000000000000a2', { role: 'admin' }),
  sup('super: an admin edit ignores internals', 'PUT', '/api/superadmin/admins/64a0000000000000000000a1', { name: 'Renamed', loginAttempts: 99, lockUntil: '2030-01-01T00:00:00.000Z', competitions: [] }),
  sup('super: logout', 'POST', '/api/auth/logout'),
  // ---- a meet admin and another meet
  signIn('admin', 'admin', 'admin@x.test', 'Admin-Pass-1'),
  admin('admin: the status of another meet', 'PATCH', `/api/competitions/${OTHER}/status`, { status: 'upcoming' }),
  admin("admin: a player's status", 'PUT', `/api/admin/players/${P(1)}/status`, { status: 'inactive' }),
  admin('admin: sets its own meet', 'POST', '/api/auth/set-competition', { competitionId: COMP }),
  admin('admin: a team of another meet by ?competition=', 'GET', `/api/admin/teams/${T(2)}?competition=${OTHER}`),
  admin('admin: switches to the ended meet', 'POST', '/api/auth/set-competition', { competitionId: ENDED }),
  admin('admin: unlock a sheet of an ended meet', 'PUT', `/api/admin/scores/${SCORE_ENDED}/unlock?competitionId=${ENDED}`, {}),
  // ---- coach payments
  signIn('dee', 'coach', 'c2@x.test', 'Coach-Pass-1'),
  dee('dee: a payment already used', 'POST', `/api/coaches/payments/verify-and-submit?competitionId=${COMP}`, paid('order_used', 'pay_used')),
  dee('dee: a payment ordered for another meet', 'POST', `/api/coaches/payments/verify-and-submit?competitionId=${OTHER}`, paid('order_ok', 'pay_ok')),
  // ---- the panel
  signIn('jo', 'judge', 'judge@x.test', 'Judge-Pass-1'),
  jo('jo: switches to the meet', 'PUT', `/api/judge/competition/${COMP}/set`),
  signIn('nia', 'judge', 'nopanel@x.test', 'Judge-Pass-2'),
  signIn('fay', 'judge', 'free@x.test', 'Judge-Pass-6'),
  fay('a judge with no seat cannot send a slip', 'POST', '/api/public/save-score', slip()),
  nia('a judge claiming Senior Judge writes its own slot', 'POST', '/api/judge/scores/save', slip({ judgeType: 'Senior Judge' })),
  nia('the same team in Competition II is its own sheet', 'POST', '/api/judge/scores/save', slip({ competitionType: 'competition_2', score: 6.2, breakdown: { ...marks, execution: 2.6 } })),
  nia('no competitionType means Competition I', 'POST', '/api/judge/scores/save', noType),
  nia('a second seat writes the role of its category', 'POST', '/api/judge/scores/save', slip({ gender: 'Female', ageGroup: 'Under16' })),
  // ---- the retired /api/scoring
  nia('scoring: read is gone', 'GET', `/api/scoring/competition/${COMP}`, undefined, { bearer: 'nia' }),
  nia('scoring: read is gone under v1', 'GET', `/api/v1/scoring/competition/${COMP}`, undefined, { bearer: 'nia' }),
  nia('scoring: write is gone', 'PUT', `/api/scoring/${SCORE_ENDED}`, { isLocked: false, remarks: 'x' }, { bearer: 'nia' }),
  // ---- a closed meet refuses its own judge
  jo('jo: switches to the ended meet', 'PUT', `/api/judge/competition/${ENDED}/set`),
  jo('a judge cannot write to an ended meet', 'POST', '/api/judge/scores/save', slip({ competition: ENDED })),
  jo('jo: switches back', 'PUT', `/api/judge/competition/${COMP}/set`),
  // ---- the Senior Judge's socket cannot correct another seat either
  { name: 'jo: a socket', socket: 'connect', as: 'jo', actor: 'jo', auth: { token: '<token>' } },
  { name: 'jo: a Senior Judge override over the socket', socket: 'emit', as: 'jo', event: 'score_update', data: { roomId: ROOM, playerId: P(1), teamId: T(1), judgeType: 'Judge 1', score: 8.5, overrideBySenior: true } },
  // ---- ten wrong passwords never lock while the lockout is off (D6)
  ...Array.from({ length: 10 }, (_, i) => anon(`coach: wrong password ${i + 1}`, 'POST', L.P.coach, { email: 'coach@x.test', password: 'Wrong-Pass-9' })),
  anon('coach: the right password still signs in', 'POST', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' }),
];

/** ACCOUNT_RATE_LIMIT_ENABLED=true: lock expiry, the judge lock, and the per-account limiter. */
function lockoutSeed() {
  const s = L.accounts();
  s.admins[3] = { ...s.admins[3], loginAttempts: 5, lockUntil: L.date(L.NOW - 1000) };
  s.coaches.push({ _id: L.oid(C(2)), firstName: 'Dee', lastName: 'Coach', email: 'c2@x.test', password: L.hash('Coach-Pass-1'), isActive: true, ...at() });
  return s;
}

const wrong = (who, role, body, n) => Array.from({ length: n }, (_, i) => anon(`${who}: wrong password ${i + 1}`, 'POST', L.P[role], { ...body, password: `Wrong-Pass-${i}` }));
const LOCKOUT_STEPS = [
  anon('an expired lock lets the user back in', 'POST', L.P.admin, { email: 'lockme@x.test', password: 'Lock-Pass-1' }),
  ...wrong('judge', 'judge', { email: 'judge@x.test' }, 5),
  anon('judge: locked even with the right password', 'POST', L.P.judge, { email: 'judge@x.test', password: 'Judge-Pass-1' }),
  ...wrong('one account', 'coach', { email: 'c2@x.test' }, 11),
  ...Array.from({ length: 12 }, (_, i) => anon(`another account: correct sign-in ${i + 1}`, 'POST', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' })),
];

(async () => {
  const fake = await startRazorpayFake({ port: FAKE_PORT, mongoUri: 'mongodb://127.0.0.1:27251/twin_test_security_e2e' });
  try {
    await recordSteps({
      label: 'security',
      script: 'security.js',
      out: OUT('security.json'),
      mongoPort: 27251,
      nodePort: 5231,
      db: 'twin_test_security_e2e',
      collections: ['admins', 'coaches', 'competitions', 'players', 'scores', 'sessionrevocations', 'transactions', 'e2e_razorpay'],
      nodeEnv: { RAZORPAY_KEY_ID: KEY_ID, RAZORPAY_KEY_SECRET: KEY_SECRET, TWINRUN_RAZORPAY_HOST: `http://127.0.0.1:${FAKE_PORT}` },
      seed: seed(),
      steps: STEPS,
      settle: () => 0,
      recordIndexes: true,
    });
  } finally {
    await fake.stop();
  }
  await recordSteps({
    label: 'security-lockout',
    script: 'security.js',
    out: OUT('security-lockout.json'),
    mongoPort: 27252,
    nodePort: 5232,
    db: 'twin_test_security_lockout_e2e',
    collections: ['admins', 'coaches', 'judges'],
    nodeEnv: { ACCOUNT_RATE_LIMIT_ENABLED: 'true' },
    seed: lockoutSeed(),
    steps: LOCKOUT_STEPS,
    settle: () => 0,
  });
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
