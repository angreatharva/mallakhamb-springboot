'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { Bindings, Comparer, tokenize } = require('../twinrun/compare');
const { encodeBody } = require('../twinrun/proxy');
const zlib = require('node:zlib');

const jwt = (claims, sig = 'sig') =>
  [{ alg: 'HS256', typ: 'JWT' }, claims].map((p) => Buffer.from(JSON.stringify(p)).toString('base64url')).join('.') + `.${sig}`;
const compare = (fn) => {
  const cmp = new Comparer(new Bindings());
  fn(cmp);
  return cmp;
};

test('tokens: ids, tokens and times are cut out of text', () => {
  const { fixed, tokens } = tokenize('id 6b0e8c90c95b7cecc36196bf at 2026-12-01T09:00:00.025Z, Tue, 01 Dec 2026 09:15:01 GMT');
  assert.deepEqual(tokens.map((t) => t.cls.name), ['oid', 'iso', 'httpdate']);
  assert.deepEqual(fixed, ['id ', ' at ', ', ', '']);
  assert.equal(tokenize('W/"94-DjJEtF99oyTHl6IeAF478YeDNG4"').tokens[0].cls.name, 'etag');
});

test('identities must pair up consistently, both ways', () => {
  const a = '6b0e8c90c95b7cecc36196b1';
  const b = '6b0e8c90c95b7cecc36196b2';
  const x = '7c0e8c90c95b7cecc36196b1';
  const y = '7c0e8c90c95b7cecc36196b2';
  assert.equal(compare((c) => { c.json('', { id: a, again: a }, { id: x, again: x }); }).diffs.length, 0);
  const swapped = compare((c) => { c.json('', { id: a, again: a }, { id: x, again: y }); });
  assert.match(swapped.diffs[0].why, /oid already bound/);
  const merged = compare((c) => { c.json('', { one: a, two: b }, { one: x, two: x }); });
  assert.match(merged.diffs[0].why, /already stands for/);
});

test('a bound identity translates the next request', () => {
  const bindings = new Bindings();
  new Comparer(bindings).string('', 'token=abc 6b0e8c90c95b7cecc36196bf', 'token=abc 7c0e8c90c95b7cecc36196bf');
  assert.equal(bindings.translate('/api/x/6b0e8c90c95b7cecc36196bf?y=1'), '/api/x/7c0e8c90c95b7cecc36196bf?y=1');
});

test('fixed text, numbers, key order and array length must match exactly', () => {
  assert.match(compare((c) => c.json('', { a: 'Mumbai' }, { a: 'Pune' })).diffs[0].why, /text differs/);
  assert.match(compare((c) => c.json('', { a: 1 }, { a: 1.0000001 })).diffs[0].why, /value differs/);
  assert.match(compare((c) => c.json('', { a: 1, b: 2 }, { b: 2, a: 1 })).diffs[0].why, /key order/);
  assert.match(compare((c) => c.json('', [1], [1, 2])).diffs[0].why, /array length/);
  assert.match(compare((c) => c.json('', { a: null }, { a: 0 })).diffs[0].why, /value differs/);
  assert.match(compare((c) => c.json('', { n: { $numberInt: '1' } }, { n: { $numberDouble: '1.0' } })).diffs[0].why, /keys/);
});

test('times may move; a time where an id was is still a difference', () => {
  assert.equal(compare((c) => c.json('', { t: '2026-12-01T09:00:00.025Z', d: { $date: { $numberLong: '1' } } }, { t: '2026-12-01T09:00:03.900Z', d: { $date: { $numberLong: '2' } } })).diffs.length, 0);
  assert.match(compare((c) => c.string('', '2026-12-01T09:00:00.025Z', '6b0e8c90c95b7cecc36196bf')).diffs[0].why, /text differs/);
});

test('JWTs are opened: claims compared, times and signature free', () => {
  const recorded = jwt({ userId: '6b0e8c90c95b7cecc36196bf', userType: 'admin', iat: 1, exp: 2 }, 'aaa');
  const same = jwt({ userId: '7c0e8c90c95b7cecc36196bf', userType: 'admin', iat: 5, exp: 9 }, 'bbb');
  const otherRole = jwt({ userId: '7c0e8c90c95b7cecc36196bf', userType: 'player', iat: 5, exp: 9 }, 'bbb');
  assert.equal(compare((c) => c.string('', recorded, same)).diffs.length, 0);
  assert.match(compare((c) => c.string('', recorded, otherRole)).diffs[0].where, /<jwt>\.userType/);
});

test('bodies: compressed bodies are compared decoded, the encoding itself must match', () => {
  const text = JSON.stringify({ success: true });
  const gz = encodeBody(zlib.gzipSync(text), 'application/json', 'gzip');
  assert.deepEqual(gz, { text, encoding: 'gzip' });
  assert.equal(compare((c) => c.body('', gz, encodeBody(zlib.gzipSync(text, { level: 1 }), 'application/json', 'gzip'))).diffs.length, 0);
  assert.match(compare((c) => c.body('', gz, encodeBody(Buffer.from(text), 'application/json'))).diffs[0].why, /encoding/);
});

test('headers: names and order exact (Content-Type aside), values through the same rules', () => {
  const rec = [['X-Correlation-ID', '1796115601675-13cdef13b7e6d5fc'], ['Vary', 'Origin'], ['Content-Type', 'application/json']];
  assert.equal(compare((c) => c.headers('', rec, [['X-Correlation-ID', '1796115609999-23cdef13b7e6d5fc'], ['Vary', 'Origin'], ['Content-Type', 'application/json']])).diffs.length, 0);
  assert.match(compare((c) => c.headers('', rec, [rec[1], rec[0], rec[2]])).diffs[0].why, /header names/);
});

test('JWTs re-pair: one second, one token on one side and two on the other', () => {
  const t1 = jwt({ userId: '6b0e8c90c95b7cecc36196bf', iat: 1 }, 'a');
  const r1 = jwt({ userId: '7c0e8c90c95b7cecc36196bf', iat: 5 }, 'b');
  const r2 = jwt({ userId: '7c0e8c90c95b7cecc36196bf', iat: 6 }, 'c');
  const bindings = new Bindings();
  const cmp = new Comparer(bindings);
  cmp.string('', t1, r1);
  cmp.string('', t1, r2);
  assert.equal(cmp.diffs.length, 0);
  assert.equal(bindings.translate(t1), r2, 'the latest pairing translates');
});

test('sealed values, rate-limit seconds, stored key order and zips', () => {
  const sealed = (iv) => `v1:${iv}:jVVSSqd7Z0oAePgni423kA==:po20eFkFqKfuuvWGE6A=`;
  assert.equal(compare((c) => c.string('', sealed('hFv6sOAWm21WdTVj'), sealed('TsWNC+3hd8zudwn+'))).diffs.length, 0);
  assert.equal(compare((c) => c.headers('', [['RateLimit-Reset', '59']], [['RateLimit-Reset', '60']])).diffs.length, 0);
  // Tomcat drops the space before the charset (K52); anything else in Content-Type still counts.
  assert.equal(compare((c) => c.headers('', [['Content-Type', 'application/json; charset=utf-8']], [['Content-Type', 'application/json;charset=utf-8']])).diffs.length, 0);
  assert.equal(compare((c) => c.headers('', [['Content-Type', 'application/json; charset=utf-8']], [['Content-Type', 'text/html;charset=utf-8']])).diffs.length, 1);
  // ... and by value, not by place (Tomcat writes it last, K53); the other headers keep their order.
  const node = [['X-Correlation-ID', '1796115609999-23cdef13b7e6d5fc'], ['Content-Type', 'application/json; charset=utf-8'], ['ETag', 'W/"2-abc"']];
  const java = [['X-Correlation-ID', '1796115609999-23cdef13b7e6d5fc'], ['ETag', 'W/"2-abc"'], ['Content-Type', 'application/json;charset=utf-8']];
  assert.equal(compare((c) => c.headers('', node, java)).diffs.length, 0);
  assert.match(compare((c) => c.headers('', node, [java[1], java[0], java[2]])).diffs[0].why, /header names/);
  assert.equal(compare((c) => c.json('', { a: 1, b: 2 }, { b: 2, a: 1 }, true)).diffs.length, 0);
  assert.match(compare((c) => c.json('', { a: 1 }, { a: 1, b: 2 }, true)).diffs[0].why, /keys differ/);
});
