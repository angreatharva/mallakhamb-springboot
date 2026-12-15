#!/usr/bin/env node
'use strict';
/**
 * Rate-limit oracle (K59): Node's own limiters (security.middleware.js factories over express-rate-limit 8.7.0, in
 * production configuration) driven through request sequences with a pinned, advancing clock, for Java's limiters:
 * contract/limits.json. Also `req.ip` as Express derives it with `trust proxy 1` (createApp).
 *
 * Each scenario runs on fresh limiter instances. A step is a request (ip, headers, cookies, body, user, route path)
 * and, for failed-only limiters, the status the response finished with; the outcome is next() or the 429, with the
 * RateLimit headers the limiter set.
 *
 *   node contract/limits.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const { EventEmitter } = require('node:events');
const { requireServer } = require('../lib/server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'limits.json');
const SECRET = 'contract-only-not-a-secret-0123456789abcdef0123456789abcdef';
let now = 1798000000000;
const realNow = Date.now;
Date.now = () => now;
const RealDate = Date;
global.Date = class extends RealDate {
  constructor(...a) { if (a.length === 0) super(now); else super(...a); }
  static now() { return now; }
};

const security = requireServer('src/middleware/security.middleware.js');
const TokenService = requireServer('src/services/auth/token.service.js');
const express = requireServer('node_modules/express');
const jwt = requireServer('node_modules/jsonwebtoken');

const quiet = { debug() {}, info() {}, warn() {}, error() {} };
const config = { get: (k) => ({ 'server.nodeEnv': 'production', 'jwt.secret': SECRET, 'jwt.expiresIn': '24h' })[k] };
const tokens = new TokenService(config, quiet, null);
const container = { resolve: (n) => (n === 'config' ? config : n === 'logger' ? quiet : n === 'tokenService' ? tokens : null) };

function make() {
  return {
    auth: security.createAuthRateLimitMiddleware(container),
    user: security.createUserRateLimitMiddleware(container),
    judgeLogin: security.createJudgeLoginRateLimitMiddleware(container),
    ...Object.fromEntries(Object.entries(security.createAccountGuessLimiters(container)).map(([k, v]) => [`account.${k}`, v])),
  };
}

async function step(limiter, s, reqCache) {
  const req = reqCache || {
    method: 'POST', ip: s.ip || '203.0.113.7', headers: { ...(s.headers || {}) }, cookies: s.cookies || {}, body: s.body,
    user: s.user, originalUrl: s.url || '/api/x', path: s.url || '/api/x', route: s.route ? { path: s.route } : undefined,
    header(n) { return this.headers[n.toLowerCase()]; },
  };
  const res = new EventEmitter();
  Object.assign(res, {
    headersSent: false, writableEnded: false, statusCode: 200, headers: {},
    setHeader(k, v) { this.headers[k] = String(v); }, append(k, v) { this.headers[k] = v; },
    status(c) { this.statusCode = c; return this; },
    json(b) { this.body = JSON.stringify(b); this.writableEnded = true; },
    send(b) { this.body = String(b); this.writableEnded = true; },
  });
  let passed = false;
  await limiter(req, res, () => { passed = true; });
  const out = passed ? { next: true } : { status: res.statusCode, body: res.body };
  out.headers = res.headers;
  if (s.finish) { res.statusCode = s.finish; res.emit('finish'); await new Promise((r) => setImmediate(r)); }
  return { out, req };
}

const MIN = 60 * 1000;
const tokenFor = (userId) => jwt.sign({ userId, userType: 'coach' }, SECRET, { expiresIn: '24h' });

function scenarios() {
  const rep = (n, s) => Array.from({ length: n }, () => ({ ...s }));
  return [
    { name: 'auth-ip', steps: [...rep(11, { limiter: 'auth', ip: '198.51.100.1' }), { limiter: 'auth', ip: '198.51.100.2' }, { advance: 15 * MIN - 1 },
      { limiter: 'auth', ip: '198.51.100.1' }, { advance: 1 }, { limiter: 'auth', ip: '198.51.100.1' }] },
    { name: 'auth-reset-seconds', steps: [{ limiter: 'auth', ip: '198.51.100.3' }, { advance: 61500 }, { limiter: 'auth', ip: '198.51.100.3' }, { advance: 14 * MIN - 61500 + 999 }, { limiter: 'auth', ip: '198.51.100.3' }] },
    { name: 'auth-ipv6-subnet', steps: [...rep(5, { limiter: 'auth', ip: '2001:db8:aa:1100::1' }), ...rep(5, { limiter: 'auth', ip: '2001:db8:aa:11ff::9' }), { limiter: 'auth', ip: '2001:db8:aa:1200::1' }, { limiter: 'auth', ip: '2001:db8:aa:1101::1' }] },
    { name: 'auth-mapped-v4', steps: [...rep(6, { limiter: 'auth', ip: '::ffff:192.0.2.5' }), ...rep(5, { limiter: 'auth', ip: '192.0.2.5' })] },
    { name: 'judge-login', steps: [...rep(5, { limiter: 'judgeLogin', body: { email: ' Judge@Example.COM ' } }), ...rep(5, { limiter: 'judgeLogin', ip: '198.51.100.9', body: { username: 'judge@example.com' } }),
      { limiter: 'judgeLogin', body: { email: 'judge@example.com' } }, { limiter: 'judgeLogin', body: { email: 'other@example.com' } },
      ...rep(10, { limiter: 'judgeLogin', ip: '198.51.100.10', body: {} }), { limiter: 'judgeLogin', ip: '198.51.100.10', body: { email: 5 } }, { limiter: 'judgeLogin', ip: '198.51.100.10', body: { email: '', username: 'u' } }] },
    { name: 'user', steps: [{ limiter: 'user' }, { limiter: 'user', cookies: { access_token_coach: 'junk' } },
      { limiter: 'user', headers: { authorization: `Bearer ${tokenFor('u1')}` } }, { limiter: 'user', cookies: { access_token_coach: tokenFor('u1') }, url: '/api/coaches/x' },
      { limiter: 'user', user: { _id: 'u1' } }, { limiter: 'user', user: { _id: 'u2' } }, { limiter: 'user', headers: { authorization: `bearer ${tokenFor('u3')}` } },
      ...rep(197, { limiter: 'user', user: { _id: 'u1' } }), { limiter: 'user', user: { _id: 'u1' } }, { limiter: 'user', headers: { authorization: `Bearer ${tokenFor('u1')}` } }] },
    { name: 'user-twice-in-one-request', steps: [{ limiter: 'user', user: { _id: 'u5' }, twice: true }, { limiter: 'user', user: { _id: 'u5' } }] },
    { name: 'failed-login-counts-failures-only', steps: [...rep(3, { limiter: 'account.failedLogin', body: { email: 'Coach@x.io' }, route: '/coaches/login', finish: 200 }),
      ...rep(10, { limiter: 'account.failedLogin', body: { email: 'coach@x.io' }, route: '/coaches/login', finish: 401 }),
      { limiter: 'account.failedLogin', body: { email: 'coach@x.io' }, route: '/coaches/login', finish: 401 },
      { limiter: 'account.failedLogin', body: { email: 'coach@x.io' }, route: '/players/login', finish: 401 },
      { limiter: 'account.failedLogin', body: { identifier: 'coach@x.io', email: 'other' }, route: '/coaches/login', finish: 401 },
      { limiter: 'account.failedLogin', body: { identifier: null, email: 'nullish@x.io' }, route: '/coaches/login', finish: 401 },
      { limiter: 'account.failedLogin', body: {}, route: '/coaches/login', finish: 401 }, { limiter: 'account.failedLogin', body: { loginId: 'PID-1 ' }, route: '/players/login', finish: 400 },
      { limiter: 'account.failedLogin', body: { username: 'x'.repeat(300) }, route: '/judge/login', finish: 401 }] },
    { name: 'reset-request-counts-everything', steps: [...rep(6, { limiter: 'account.resetRequest', body: { email: 'a@b.io' }, route: '/auth/forgot-password', finish: 200 })] },
    { name: 'reset-guess', steps: [...rep(11, { limiter: 'account.resetGuess', body: { email: 'a@b.io' }, route: '/auth/verify-otp', finish: 400 }), { advance: 15 * MIN }, { limiter: 'account.resetGuess', body: { email: 'a@b.io' }, route: '/auth/verify-otp', finish: 400 }] },
  ];
}

async function run(sc) {
  const limiters = make();
  const out = [];
  for (const s of sc.steps) {
    if (s.advance) { now += s.advance; out.push({ advance: s.advance }); continue; }
    const first = await step(limiters[s.limiter], s);
    if (s.twice) {
      const second = await step(limiters[s.limiter], s, first.req);
      out.push({ ...s, outcome: [first.out, second.out] });
    } else out.push({ ...s, outcome: first.out });
  }
  return { name: sc.name, steps: out };
}

function ipCases() {
  const app = express();
  app.set('trust proxy', 1);
  const cases = [
    ['127.0.0.1', undefined], ['127.0.0.1', '203.0.113.9'], ['127.0.0.1', '10.0.0.1, 203.0.113.9'], ['127.0.0.1', '10.0.0.1,203.0.113.9 '],
    ['127.0.0.1', ' , 203.0.113.9'], ['127.0.0.1', '203.0.113.9,'], ['::ffff:127.0.0.1', '2001:db8::1'], ['::1', undefined], ['::ffff:10.0.0.5', undefined],
    ['127.0.0.1', 'not-an-ip'], ['127.0.0.1', '203.0.113.9:443'], ['127.0.0.1', '[2001:db8::1]'], ['127.0.0.1', ''],
  ];
  return cases.map(([remote, xff]) => {
    const req = Object.create(app.request);
    req.app = app;
    req.headers = xff === undefined ? {} : { 'x-forwarded-for': xff };
    req.connection = req.socket = { remoteAddress: remote };
    return { remote, xff: xff === undefined ? null : xff, ip: req.ip };
  });
}

async function build() {
  const out = { about: 'Generated by tools/node/contract/limits.js from Node (security.middleware.js limiters, express-rate-limit 8.7.0, production limits) with a pinned clock; do not edit.', jwtSecret: SECRET, start: now, scenarios: [], ip: ipCases() };
  for (const sc of scenarios()) out.scenarios.push(await run(sc));
  return out;
}

if (require.main === module) {
  console.warn = console.error = () => {}; // express-rate-limit's validation checks log about the fake request
  build().then((json) => {
    Date.now = realNow;
    const text = `${JSON.stringify(json, null, 1)}\n`;
    if (process.argv.includes('--check')) {
      if (fs.readFileSync(OUT, 'utf8') !== text) { console.error('contract/limits.json differs from what Node answers now'); process.exitCode = 1; } else console.log('limits: up to date');
    } else {
      fs.writeFileSync(OUT, text);
      console.log(`limits: ${json.scenarios.length} scenarios, ${json.scenarios.reduce((n, s) => n + s.steps.length, 0)} steps, ${json.ip.length} ip cases`);
    }
    setTimeout(() => process.exit(process.exitCode || 0), 10);
  }).catch((e) => { console.error(e); process.exit(1); });
}
module.exports = { build };
