#!/usr/bin/env node
'use strict';
/**
 * Metrics oracle: Node's real server in production (contract/login.js's settings) answering GET /metrics, with no
 * METRICS_TOKEN (contract/metrics-off.json) and with one (contract/metrics.json): the token check, then a fixed set of
 * requests (route labels, logins per role, score saves, webhooks, an email, socket events) and what the scrape counts
 * after them. Scrapes are compared as lib/metrics-text.js normalises them.
 *
 *   node contract/metrics.js [--check]
 */
const path = require('node:path');
const crypto = require('node:crypto');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const CONTRACT = path.join(__dirname, '..', '..', '..', 'contract');
const COMP = '64c000000000000000000009';
const TEAM = '64f0000000000000000000f1';
const DAY = 864e5;
const WEBHOOK_SECRET = 'twinrun-only-not-a-secret-webhook';

function seed() {
  const s = L.accounts();
  const at = (ms) => ({ createdAt: L.date(L.NOW - ms), updatedAt: L.date(L.NOW - ms), __v: 0 });
  s.teams = [{ _id: L.oid(TEAM), name: 'Tigers', coach: L.oid('64a0000000000000000000c1'), coCoaches: [], isActive: true, ...at(DAY) }];
  s.competitions = [...s.competitions, {
    _id: L.oid(COMP), name: 'Admin Meet', level: 'district', place: 'Pune', year: 2026, status: 'ongoing', legacyFinals: true,
    startDate: L.date(L.NOW - DAY), endDate: L.date(L.NOW + 6 * DAY), competitionTypes: ['competition_1', 'competition_2'],
    admins: [], ageGroups: [], customAgeGroups: [], isDeleted: false, registeredTeams: [], ...at(DAY),
  }];
  return s;
}

const keep = { keepHeaders: ['cache-control', 'www-authenticate'] };
const bearer = (t) => ({ Authorization: `Bearer ${t}` });
const basic = (pair) => ({ Authorization: `Basic ${Buffer.from(pair).toString('base64')}` });
const get = (name, p, extra = {}) => ({ name, actor: 'anon', method: 'GET', path: p, ...extra });
const refused = (name, sendHeaders) => get(name, '/metrics', { ...keep, ...(sendHeaders ? { sendHeaders } : {}) });
const scrape = (name, sendHeaders = bearer('metrics-one')) => get(name, '/metrics', { ...keep, sendHeaders, metrics: true });
const login = (name, actor, p, body) => ({ name, actor, method: 'POST', path: p, body });
const hook = (name, body, signed) => ({
  name, actor: 'anon', method: 'POST', path: '/api/webhooks/razorpay', body,
  ...(signed ? { sendHeaders: { 'x-razorpay-signature': crypto.createHmac('sha256', WEBHOOK_SECRET).update(JSON.stringify(body)).digest('hex') } } : {}),
});
const sheet = { teamId: TEAM, gender: 'Male', ageGroup: 'Under14', competitionType: 'competition_1', playerScores: [{ playerId: '64a00000000000000000dd01', playerName: 'P1', apparatus: 'Pole Mallakhamb', judgeScores: { seniorJudge: 8, judge1: 7, judge2: 7.5, judge3: 8 } }] };
const save = (name, body) => ({ name, actor: 'admin', method: 'POST', path: `/api/admin/scores/save?competitionId=${COMP}`, userType: 'admin', body });

const OFF = [refused('no token configured: not there'), refused('no token configured, one sent: not there', bearer('metrics-one')), get('the scrape path with a slash', '/METRICS/', keep)];

const STEPS = [
  refused('no credential: 401'),
  refused('a wrong token', bearer('metrics-three')),
  refused('a wrong password', basic('grafana:metrics-three')),
  refused('a token without a scheme', { Authorization: 'metrics-one' }),
  scrape('a first scrape, by Bearer'),
  scrape('by Basic, the second token of the list', basic('grafana:metrics-two')),
  // ---- logins, per role
  login('admin: signs in', 'admin', L.P.admin, { email: 'admin@x.test', password: 'Admin-Pass-1' }),
  login('admin: wrong password', 'nobody', L.P.admin, { email: 'admin@x.test', password: 'Wrong-Pass-1' }),
  login('admin: locked', 'nobody', L.P.admin, { email: 'oldlock@x.test', password: 'Old-Pass-1' }),
  login('super admin: signs in', 'super', L.P.superadmin, { email: 'super@x.test', password: 'Super-Pass-1' }),
  login('coach: signs in', 'coach', L.P.coach, { email: 'coach@x.test', password: 'Coach-Pass-1' }),
  login('coach: no such account', 'nobody', L.P.coach, { email: 'nobody@x.test', password: 'Coach-Pass-1' }),
  login('player: signs in', 'player', L.P.player, { identifier: 'pia.one.010110', password: 'Player-Pass-1' }),
  login('player: wrong password', 'nobody', L.P.player, { identifier: 'pia.one.010110', password: 'Wrong-Pass-1' }),
  login('judge: signs in', 'judge', L.P.judge, { email: 'judge@x.test', password: 'Judge-Pass-1' }),
  login('judge: wrong password', 'nobody', L.P.judge, { email: 'judge@x.test', password: 'Wrong-Pass-1' }),
  // ---- route labels
  get('health', '/api/health'),
  get('health, with a slash, in capitals', '/API/Health/'),
  get('ready, versioned', '/api/v1/health/ready'),
  get('live: not counted', '/api/health/live', { maskNumbers: ['uptime'] }),
  get('ping: not counted', '/api/v1/health/ping', { maskNumbers: ['uptime'] }),
  get('an unknown API path', '/api/nothing-here'),
  get('an unknown path under a router', '/api/v1/admin/nothing-here'),
  get('an unknown path outside the API', '/nothing-here'),
  get('an unknown public path', '/api/public/competitions/64c000000000000000000009'),
  get('me: no session', '/api/v1/auth/me'),
  get('a router guard: no session', '/api/superadmin/admins'),
  get('a desk router guard: no session', '/api/desk/meets'),
  get('a route guard: a coach on an admin route', '/api/admin/dashboard', { actor: 'coach', userType: 'coach' }),
  { name: 'refused before routing: CSRF', actor: 'admin', method: 'POST', path: `/api/admin/scores/save?competitionId=${COMP}`, sendHeaders: { 'X-CSRF-Token': 'wrong' }, body: {} },
  { name: 'refused before routing: a broken body', actor: 'anon', method: 'POST', path: L.P.admin, raw: { type: 'application/json', base64: Buffer.from('{"email":').toString('base64') } },
  get('a parameter route', '/api/v1/competitions/status/ongoing'),
  get('a parameter route, in capitals: the mount as sent', '/API/V1/Competitions/64c000000000000000000009'),
  get('a parameter route behind a router guard', '/api/superadmin/teams/64f0000000000000000000f1'),
  get('a parameter route, signed in', '/api/superadmin/teams/64f0000000000000000000f1', { actor: 'super', userType: 'superadmin' }),
  get('refused before routing: an origin not allowed', '/api/health', { sendHeaders: { Origin: 'https://evil.example' } }),
  // ---- business counters
  save('score: rejected', {}),
  save('score: accepted', sheet),
  hook('webhook: no signature', { event: 'payment.captured' }, false),
  hook('webhook: an event nobody handles', { event: 'refund.created' }, true),
  hook('webhook: no matching order', { event: 'payment.captured', payload: { payment: { entity: { order_id: 'order_none' } } } }, true),
  { name: 'email: a reset code sent', actor: 'anon', method: 'POST', path: '/api/auth/forgot-password', body: { email: 'admin@x.test' }, settleMs: 1000 },
  // ---- sockets
  { name: 'socket: connects', socket: 'connect', as: 'adm', actor: 'admin', auth: { token: '<token>' } },
  { name: 'socket: joins a scoring room', socket: 'emit', as: 'adm', event: 'join_scoring_room', data: { roomId: 'scoring_Male_Under14_competition_1' } },
  { name: 'socket: joins a competition room', socket: 'emit', as: 'adm', event: 'join_competition_room', data: { competitionId: COMP } },
  { name: 'socket: a handler that throws', socket: 'emit', as: 'adm', event: 'join_scoring_room', data: {} },
  scrape('after the requests'),
  { name: 'socket: leaves', socket: 'disconnect', as: 'adm', actor: 'admin' },
  scrape('after the socket left'),
];

const run = (label, nodeEnv, steps, port) => recordSteps({
  label,
  script: 'metrics.js',
  out: path.join(CONTRACT, `${label}.json`),
  mongoPort: port,
  nodePort: port - 22000,
  db: 'twin_test_metrics_e2e',
  collections: ['scores'],
  seed: seed(),
  steps,
  nodeEnv,
  settle: (step) => step.settleMs || 0,
});

(async () => {
  await run('metrics-off', {}, OFF, 27260);
  await run('metrics', { METRICS_TOKEN: 'metrics-one,metrics-two', RAZORPAY_WEBHOOK_SECRET: WEBHOOK_SECRET }, STEPS, 27261);
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
