'use strict';
/**
 * Golden vectors for V8's Array.prototype.sort itself (finding F16): the engines sort with comparators that are not
 * transitive (ties within an epsilon), so Java's JsSort must be V8's TimSort step for step, galloping merges included.
 * The arrays reach several hundred elements, past the 64 where V8 stops sorting in one run, with values from small
 * pools so that near-ties and reversed runs are everywhere. Node's own sort is the oracle.
 */
const { fc } = require('./arb');

/** Values on a 0.05 grid around a few centres, with float noise, so |x - y| <= eps holds in chains. */
const value = fc.oneof(
  { weight: 4, arbitrary: fc.integer({ min: 0, max: 40 }).map((i) => i * 0.05) },
  { weight: 3, arbitrary: fc.integer({ min: 0, max: 40 }).map((i) => i * 0.05 + (i % 3) * 1e-7) },
  { weight: 1, arbitrary: fc.integer({ min: 0, max: 2000 }).map((i) => i / 1000) },
);

/** Runs that V8's CountAndMakeRun finds (ascending, strictly descending), then noise. */
const shaped = fc.oneof(
  { weight: 3, arbitrary: fc.array(value, { minLength: 0, maxLength: 400 }) },
  { weight: 2, arbitrary: fc.array(value, { minLength: 60, maxLength: 400 }).map((a) => [...a].sort((x, y) => x - y)) },
  { weight: 2, arbitrary: fc.array(value, { minLength: 60, maxLength: 400 }).map((a) => [...a].sort((x, y) => y - x)) },
  {
    weight: 2,
    arbitrary: fc.tuple(fc.array(value, { minLength: 30, maxLength: 200 }), fc.array(value, { minLength: 30, maxLength: 200 }))
      .map(([a, b]) => [...[...a].sort((x, y) => x - y), ...[...b].sort((x, y) => x - y)]),
  },
  // many natural runs of uneven lengths, ascending and descending: deep run stacks, so both of MergeCollapse's
  // invariants are exercised (and the galloping merges in both directions)
  {
    weight: 3,
    arbitrary: fc.array(fc.tuple(fc.array(value, { minLength: 2, maxLength: 140 }), fc.boolean()), { minLength: 4, maxLength: 14 })
      .map((chunks) => chunks.flatMap(([c, up]) => [...c].sort((x, y) => (up ? x - y : y - x)))),
  },
);

const eps = fc.constantFrom(0, 1e-6, 0.05, 0.1);

/** Each element tagged with its index, so the output shows where every element went (stability, ties). */
const tag = (a) => a.map((v, i) => ({ v, i }));

const operations = {
  // the tie-breaker's shape: equal within eps, otherwise ascending
  sortWithin: {
    run: (a, e) => tag(a).sort((x, y) => (Math.abs(x.v - y.v) <= e ? 0 : x.v - y.v)).map((t) => t.i),
    args: fc.tuple(shaped, eps),
  },
  // descending by a rounded key: transitive, but full of equal keys (stability)
  sortRoundedDesc: {
    run: (a) => tag(a).sort((x, y) => Math.round(y.v * 10) - Math.round(x.v * 10)).map((t) => t.i),
    args: fc.tuple(shaped),
  },
  // a comparator that answers NaN sometimes (V8 reads NaN as 0)
  sortWithNaN: {
    run: (a) => tag(a).sort((x, y) => (x.v === y.v ? NaN : x.v - y.v)).map((t) => t.i),
    args: fc.tuple(shaped),
  },
};

const counts = {
  sortWithin: { committed: 600, full: 20000 },
  sortRoundedDesc: { committed: 300, full: 10000 },
  sortWithNaN: { committed: 300, full: 10000 },
};

module.exports = { name: 'jssort', operations, curated: () => ({}), counts };
