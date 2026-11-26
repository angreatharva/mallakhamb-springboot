'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const { maskExchange, maskString, renderMarkdown } = require('../contract/render');
const { buildCases, ROLES } = require('../contract/cases');

const jwt = `eyJhbGciOiJIUzI1NiJ9.${Buffer.from('{"userId":"x"}').toString('base64url')}.c2lnbmF0dXJlc2lnbmF0dXJl`;

test('maskString replaces volatile tokens by class, and the CSP nonce', () => {
  assert.equal(maskString(`access_token_coach=${jwt}; Path=/`), 'access_token_coach=<jwt>; Path=/');
  assert.equal(maskString("script-src 'self' 'nonce-AAAAAAAAAAAAAAAAAAAAAA=='"), "script-src 'self' 'nonce-<nonce>'");
  assert.equal(maskString('Thu, 01 Jan 2026 00:00:00 GMT'), '<httpdate>');
});

test('maskExchange parses JSON bodies, hides passwords and uptime, truncates large bodies', () => {
  const x = maskExchange({
    id: 'a',
    about: 'b',
    request: { method: 'POST', path: '/p', headers: [['Cookie', `csrf-token=x`]], body: { text: JSON.stringify({ email: 'e@x.test', password: 'secret' }) } },
    response: { status: 200, headers: [], body: { text: JSON.stringify({ status: 'alive', uptime: 12.5, token: jwt }) } },
  });
  assert.deepEqual(x.request.body, { json: { email: 'e@x.test', password: '<password>' } });
  assert.deepEqual(x.response.body, { json: { status: 'alive', uptime: '<number>', token: '<jwt>' } });
  const big = maskExchange({ id: 'c', about: '', request: { method: 'POST', path: '/', headers: [], body: { text: 'x'.repeat(5000) } }, response: { status: 413, headers: [], body: { text: '' } } });
  assert.deepEqual(big.request.body, { truncated: true, chars: 5000 });
});

test('buildCases covers every role and the platform edge cases, ids unique', () => {
  const logins = Object.fromEntries(ROLES.map((r) => [r, { path: `/api/${r}/login`, body: {} }]));
  const cases = buildCases({ logins, origin: 'https://o.test', newClient: () => ({ cookie: () => 'tok' }) });
  const ids = cases.map((c) => c.id);
  assert.equal(new Set(ids).size, ids.length);
  for (const r of ROLES) for (const s of ['login', 'session', 'refresh', 'logout', 'after-logout']) assert.ok(ids.includes(`${r}-${s}`), `${r}-${s}`);
  for (const id of ['health-live', 'http-redirect', 'bad-host', 'cors-preflight', 'csrf-missing', 'csrf-invalid', 'csrf-signed-header-only', 'too-large', 'forbidden']) assert.ok(ids.includes(id), id);
  assert.equal(cases.find((c) => c.id === 'csrf-missing').request(cases[0].client).headers['X-CSRF-Token'], undefined);
});

test('renderMarkdown lists the baseline headers, every cookie and each outcome', () => {
  const ex = (id, status, headers, body) => ({ id, about: id, request: { method: 'GET', path: '/x', headers: [] }, response: { status, headers, body: { json: body } } });
  const md = renderMarkdown([
    ex('health-live', 200, [['X-Frame-Options', 'DENY']], { status: 'alive' }),
    ex('csrf-token', 200, [['X-Frame-Options', 'DENY'], ['Set-Cookie', 'csrf-token=<csrf>; Path=/; Secure; SameSite=None']], { success: true }),
    ex('csrf-missing', 403, [], { success: false, error: { code: 'CSRF_TOKEN_MISSING', message: 'CSRF token missing' } }),
  ], { origin: 'https://o.test', host: 'h.test' });
  assert.match(md, /\| `X-Frame-Options` \| `DENY` \|/);
  assert.match(md, /\| csrf-token \| `csrf-token` \| `<csrf>` \| `Path=\/; Secure; SameSite=None` \|/);
  assert.match(md, /\| csrf-missing \| `GET \/x` \| 403 \| `CSRF_TOKEN_MISSING` \| CSRF token missing \|/);
  assert.match(md, /\| csrf-missing \|  \| `x-frame-options` \|/);
});
