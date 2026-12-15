'use strict';
const { test } = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const RANDOM = path.join(__dirname, '..', 'twinrun', 'random-preload.js');
const draw = (seed) => JSON.parse(execFileSync(process.execPath, ['--require', RANDOM, '-e', `
  const { next } = require(${JSON.stringify(RANDOM)});
  const c = require('node:crypto');
  const words = [next(), next(), next()];
  const ints = [c.randomInt(10), c.randomInt(100000, 1000000), c.randomInt(0, 2)];
  c.randomInt(5, 9, (e, n) => console.log(JSON.stringify({ words, ints, async: n })));
`], { encoding: 'utf8', env: { ...process.env, TWINRUN_SEED: String(seed) } }));

test('seeded randomInt: the pinned mulberry32 sequence Java must reproduce', () => {
  const out = draw(20261219);
  assert.deepEqual(out.words, [3076533518, 672413146, 1780312709]);
  assert.deepEqual(out.ints, [8, 973420, 1]);
  assert.ok(out.async >= 5 && out.async < 9);
  assert.deepEqual(draw(20261219), out, 'same seed, same draws');
  assert.notDeepEqual(draw(7).words, out.words);
});
