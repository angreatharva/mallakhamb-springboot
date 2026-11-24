'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const { encode, decode, line } = require('../golden/codec');
const { requireServer } = require('../lib/server');

test('codec keeps -0, NaN, Infinity and undefined arguments', () => {
  const args = [-0, NaN, Infinity, -Infinity, undefined, 1.5, { a: undefined, b: -0 }];
  const back = decode(JSON.parse(JSON.stringify(encode(args))));
  assert.ok(Object.is(back[0], -0));
  assert.ok(Number.isNaN(back[1]));
  assert.equal(back[2], Infinity);
  assert.equal(back[3], -Infinity);
  assert.equal(back[4], undefined);
  assert.equal(back[5], 1.5);
  assert.deepEqual(Object.keys(back[6]), ['b']);
  assert.ok(Object.is(back[6].b, -0));
});

test('codec records the arguments as they were before the engine ran', () => {
  const mutate = (o) => { o.x = 2; return o.x; };
  assert.equal(line('m', [{ x: 1 }], mutate), '{"op":"m","args":[{"x":1}],"out":2}');
});

test('codec records a throw instead of an output', () => {
  assert.equal(line('t', [], () => { throw new Error('boom'); }), '{"op":"t","args":[],"throws":{"type":"Error","message":"boom"}}');
});

test('the guard refuses Server modules that would read Server/.env, before they run', () => {
  const before = Object.keys(process.env).length;
  assert.throws(() => requireServer('src/config/config-manager'), /forbidden/);
  assert.equal(Object.keys(process.env).length, before);
});

test('the scoring engine loads under the guard', () => {
  const { calculateIndividualScore } = requireServer('src/utils/scoring/calculation.util');
  assert.equal(calculateIndividualScore({ seniorJudge: 8.5, judge1: 8.4, judge2: 8.6 }, 3).averageMarks, 8.5);
});

test('codec keeps Dates (valid and invalid) and Sets', () => {
  const back = decode(JSON.parse(JSON.stringify(encode([new Date('2026-12-05T23:59:59.999Z'), new Date('x'), new Set(['a', 'b'])]))));
  assert.equal(back[0].toISOString(), '2026-12-05T23:59:59.999Z');
  assert.ok(Number.isNaN(back[1].getTime()));
  assert.deepEqual([...back[2]], ['a', 'b']);
});

test('a throw records its type and message', () => {
  class ValidationError extends Error { constructor(m) { super(m); this.name = 'ValidationError'; } }
  assert.equal(line('v', [], () => { throw new ValidationError('no'); }), '{"op":"v","args":[],"throws":{"type":"ValidationError","message":"no"}}');
});
