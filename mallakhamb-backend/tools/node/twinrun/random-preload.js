'use strict';
/**
 * Preloaded into the server under test: `crypto.randomInt` draws from a seeded generator, so the same requests in
 * the same order give the same lot draws, OTP codes and generated passwords on every run (04 §2, "randomness").
 *
 * The generator is the twin-run's own, not V8's: mulberry32 over 32-bit integers, and
 * randomInt(min, max) = min + floor(u * (max - min)) with u = next() / 2^32. The Java side's twin-run profile
 * implements exactly this, so both servers draw the same numbers. Random *bytes* (tokens, nonces, IVs, uuids) stay
 * random: the comparison pairs or ignores them (compare.js).
 */
const crypto = require('node:crypto');

const seed = Number(process.env.TWINRUN_SEED ?? '20261219');
if (!Number.isInteger(seed)) throw new Error('twinrun random: TWINRUN_SEED must be an integer');

let state = seed >>> 0;
/** mulberry32: the next 32-bit unsigned integer. */
function next() {
  state = (state + 0x6d2b79f5) >>> 0;
  let t = state;
  t = Math.imul(t ^ (t >>> 15), t | 1);
  t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
  return (t ^ (t >>> 14)) >>> 0;
}

crypto.randomInt = function twinrunRandomInt(a, b, c) {
  const twoArgs = typeof b === 'number';
  const min = twoArgs ? a : 0;
  const max = twoArgs ? b : a;
  const callback = twoArgs ? c : b;
  if (!Number.isSafeInteger(min) || !Number.isSafeInteger(max) || max <= min) {
    throw new RangeError(`twinrun random: bad range [${min}, ${max})`);
  }
  const value = min + Math.floor((next() / 2 ** 32) * (max - min));
  if (typeof callback === 'function') {
    process.nextTick(() => callback(null, value));
    return undefined;
  }
  return value;
};

module.exports = { next };
