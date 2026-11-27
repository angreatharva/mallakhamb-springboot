#!/usr/bin/env node
'use strict';
/**
 * Cookies and CSRF oracle (K55): Node's own cookie-parser, Express's res.cookie/res.clearCookie and
 * csrf.middleware.js, run in-process on fake requests, for Java's NodeCookies, CsrfTokens and CsrfFilter:
 * contract/csrf.json.
 *
 * Deterministic: JWT_SECRET is a fixed test value (never a real one), tokens are minted for a "now" in 2100 (valid
 * until then; one minted at 0 is expired), and Date.now is pinned while Set-Cookie strings are made.
 *
 *   node contract/csrf.js [--check]
 */
const fs = require('node:fs');
const path = require('node:path');
const { requireServer } = require('../lib/server');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'csrf.json');
const SECRET = 'contract-only-not-a-secret-0123456789abcdef0123456789abcdef';
process.env.JWT_SECRET = SECRET;
const FUTURE = 4102444800000; // 2100-01-01
const NOW = 1798000000000;

const cookieParser = requireServer('node_modules/cookie-parser');
const express = requireServer('node_modules/express');
const csrf = requireServer('src/middleware/csrf.middleware.js');

function parseCookies(header) {
  const req = { headers: header === null ? {} : { cookie: header } };
  cookieParser()(req, {}, () => {});
  return JSON.stringify(req.cookies);
}

/** Express's res.cookie / res.clearCookie on a real Express response object, Date.now pinned. */
function setCookies(calls) {
  const app = express();
  const res = Object.create(app.response);
  const headers = {};
  res.req = { secret: undefined };
  res.app = app;
  res.getHeader = (k) => headers[k.toLowerCase()];
  res.setHeader = (k, v) => { headers[k.toLowerCase()] = v; };
  const real = Date.now;
  Date.now = () => NOW;
  try {
    for (const [fn, ...args] of calls) res[fn](...args);
  } finally {
    Date.now = real;
  }
  const v = headers['set-cookie'];
  return Array.isArray(v) ? v : v ? [v] : [];
}

function decide(method, headers) {
  const mw = csrf.createCsrfMiddleware();
  const req = { method, headers: { ...headers } };
  cookieParser()(req, {}, () => {});
  let out = null;
  const res = { status(c) { this.code = c; return this; }, json(b) { out = { status: this.code, body: JSON.stringify(b) }; } };
  try {
    mw(req, res, () => { out = { next: true }; });
  } catch (e) {
    out = { threw: e.message };
  }
  return out;
}

/** csrf.middleware.js draws its nonce from crypto.randomBytes: made deterministic while the vectors' tokens are minted. */
function mint(now, fill) {
  const crypto = require('node:crypto');
  const real = crypto.randomBytes;
  crypto.randomBytes = (n) => Buffer.alloc(n, fill);
  try {
    return csrf.generateCsrfToken(now);
  } finally {
    crypto.randomBytes = real;
  }
}

function build() {
  const good = mint(FUTURE, 0xa5);
  const other = mint(FUTURE, 0x3c);
  const expired = mint(0, 0x11);
  const [nonce, exp, sig] = good.split('.');
  const tampered = [`${nonce.slice(0, -1)}${nonce.endsWith('0') ? '1' : '0'}`, exp, sig].join('.');

  const cookieHeaders = [null, '', 'a', 'a=1', 'a=1; b=2', ' a = 1 ;b=2 ', 'a=1; a=2', 'a="q"', 'a="', 'a=%41%42', 'a=%E2%82%AC', 'a=%zz', 'a=%E2%82',
    'j=j:{"x":1}', 'j=j:[1,2]', 'j=j:0', 'j=j:"s"', 'j=j:bad', 'j=j:null', 'k=v; =x; ;y', '__proto__=1; b=2', 'a=b=c', 'a=1;;b=2', 'x=1;y', '\ta=\t1\t',
    'csrf-token=abc; access_token_coach=t', 'csrf-token=; refresh_token=r', 'n=%22quoted%22', 'u=%F0%9F%98%80', 'a=1, b=2'];

  const cookies = cookieHeaders.map((h) => ({ header: h, cookies: parseCookies(h) }));

  const setCookie = [
    { calls: [['cookie', 'csrf-token', good, { secure: true, sameSite: 'none', httpOnly: false, maxAge: csrf.TOKEN_TTL_MS }]] },
    { calls: [['cookie', 'csrf-token', 'v', { secure: false, sameSite: 'lax', httpOnly: false, maxAge: csrf.TOKEN_TTL_MS }]] },
    { calls: [['cookie', 'access_token_coach', 'a.b.c', { httpOnly: true, secure: true, sameSite: 'none', path: '/', maxAge: 900000 }]] },
    { calls: [['cookie', 'refresh_token_coach', 'ff00', { httpOnly: true, secure: true, sameSite: 'none', path: '/api/auth/refresh', maxAge: 604800000 }]] },
    { calls: [['cookie', 'x', 'a b;c=d"é', { maxAge: 1500 }]] },
    { calls: [['clearCookie', 'access_token_coach', { httpOnly: true, secure: true, sameSite: 'none', path: '/' }],
      ['clearCookie', 'refresh_token', { httpOnly: true, secure: false, sameSite: 'lax', path: '/api/auth/refresh' }]] },
  ].map((c) => ({ ...c, setCookie: setCookies(c.calls) }));

  const H = (o) => o;
  const decisions = [
    ['GET', H({})], ['HEAD', H({})], ['OPTIONS', H({})], ['get', H({})], ['POST', H({})], ['PUT', H({})], ['DELETE', H({})], ['PATCH', H({})],
    ['POST', H({ authorization: 'Bearer x' })], ['POST', H({ authorization: 'bearer x' })], ['POST', H({ authorization: 'Bearer' })], ['POST', H({ authorization: 'Basic x' })],
    ['POST', H({ cookie: `csrf-token=${good}` })], ['POST', H({ cookie: `csrf-token=${good}`, 'x-csrf-token': good })],
    ['POST', H({ cookie: `csrf-token=${good}`, 'x-csrf-token': other })], ['POST', H({ cookie: `csrf-token=${good}`, 'x-csrf-token': 'not-the-token' })],
    ['POST', H({ cookie: 'csrf-token=anything', 'x-csrf-token': 'anything' })], ['POST', H({ cookie: 'csrf-token=', 'x-csrf-token': good })],
    ['POST', H({ 'x-csrf-token': good })], ['POST', H({ 'x-csrf-token': other })], ['POST', H({ 'x-csrf-token': expired })], ['POST', H({ 'x-csrf-token': tampered })],
    ['POST', H({ 'x-csrf-token': 'a.b.c' })], ['POST', H({ 'x-csrf-token': `${good}.x` })], ['POST', H({ 'x-csrf-token': `${nonce}.zz!.${sig}` })], ['POST', H({ 'x-csrf-token': `${nonce}..${sig}` })],
    ['POST', H({ cookie: 'access_token_coach=t', 'x-csrf-token': good })], ['POST', H({ cookie: 'refresh_token=r', 'x-csrf-token': good })],
    ['POST', H({ cookie: 'access_token_coach=', 'x-csrf-token': good })], ['POST', H({ cookie: 'access_token_nobody=t', 'x-csrf-token': good })],
    ['POST', H({ cookie: 'other=1', 'x-csrf-token': good })], ['POST', H({ cookie: 'csrf-token=j:{"a":1}', 'x-csrf-token': 'j:{"a":1}' })],
    ['POST', H({ cookie: 'csrf-token=%C3%A9', 'x-csrf-token': 'éé' })], ['POST', H({ cookie: 'csrf-token=ab', 'x-csrf-token': 'é' })],
    ['POST', H({ 'x-csrf-token': '' })], ['POST', H({ cookie: 'csrf-token=%C3%A9', 'x-csrf-token': 'x' })], ['POST', H({ cookie: `csrf-token=${good}; access_token=t`, 'x-csrf-token': good })],
  ].map(([method, headers]) => ({ method, headers, outcome: decide(method, headers) }));

  return {
    about: 'Generated by tools/node/contract/csrf.js from Node (cookie-parser, Express res.cookie, csrf.middleware.js); do not edit.',
    jwtSecret: SECRET,
    now: NOW,
    tokens: { good, other, expired, tampered, goodValid: csrf.verifySignedToken(good, NOW), expiredValid: csrf.verifySignedToken(expired, NOW) },
    cookies,
    setCookie,
    decisions,
  };
}

if (require.main === module) {
  const text = `${JSON.stringify(build(), null, 1)}\n`;
  if (process.argv.includes('--check')) {
    if (fs.readFileSync(OUT, 'utf8') !== text) { console.error('contract/csrf.json differs from what Node answers now'); process.exitCode = 1; } else console.log('csrf: up to date');
  } else {
    fs.writeFileSync(OUT, text);
    console.log('csrf: written');
  }
}
module.exports = { build };
