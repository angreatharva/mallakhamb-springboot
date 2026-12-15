'use strict';
/**
 * Golden vectors for the deterministic parts of the running order.
 *
 * The lot draw itself is a Fisher-Yates shuffle on crypto.randomInt: random
 * by design, so it has no vectors (Java's draw is tested for being a uniform
 * permutation instead). What is pinned: the category identity (type slug
 * normalisation), and the order athletes and teams are listed in when no
 * position is stored, which is `localeCompare` on the name: ICU collation,
 * so Latin case, spacing, digits and Devanagari names all matter.
 */
const { fc, COMPETITION_TYPES, name } = require('./arb');
const { requireServer } = require('../../lib/server');

const PerformanceOrderService = requireServer('src/services/competition/performance-order.service', { allowMongoose: true });
const cop = requireServer('src/config/cop-rules');

const service = new PerformanceOrderService({ logger: { debug() {}, info() {}, warn() {}, error() {} } });

const rows = fc.array(
  fc.record({
    name,
    position: fc.oneof({ weight: 3, arbitrary: fc.integer({ min: 1, max: 12 }) }, { weight: 3, arbitrary: fc.constant(undefined) }, { weight: 1, arbitrary: fc.constantFrom('3', null, 2.5, -1) }),
  }).map((r, i) => r),
  { maxLength: 12 },
).map((list) => list.map((r, i) => ({ id: `r${i}`, ...r })));

const filters = fc.record(
  {
    gender: fc.oneof(fc.constantFrom('Male', 'Female'), fc.constantFrom('', undefined)),
    ageGroup: fc.oneof(fc.constantFrom('Under12', 'AllAges', 'CustomOpen'), fc.constantFrom('', undefined)),
    competitionType: fc.oneof(fc.constantFrom(...COMPETITION_TYPES), fc.constantFrom('Competition IV', 'competition 2', '', undefined)),
  },
  { requiredKeys: [] },
);

const operations = {
  sortByStoredPosition: { run: (r) => service.sortByStoredPosition(r, (row) => row.name), args: fc.tuple(rows) },
  buildIdentity: { run: (id, f) => service.buildIdentity(id, f), args: fc.tuple(fc.oneof(fc.constant('665f1c2e9b1e8a0012345678'), fc.constantFrom('', null, undefined)), fc.oneof(filters, fc.constant(undefined))) },
  toCompetitionTypeSlug: { run: (t) => cop.toCompetitionTypeSlug(t), args: fc.tuple(fc.oneof(fc.constantFrom(...COMPETITION_TYPES), fc.constantFrom('Competition IV', 'competition II', ' Competition I', 'COMPETITION_1', '', null, undefined, 2))) },
  toCompetitionTypeDisplay: { run: (t) => cop.toCompetitionTypeDisplay(t), args: fc.tuple(fc.oneof(fc.constantFrom(...COMPETITION_TYPES), fc.constantFrom('Competition IV', 'competition II', ' Competition I', 'COMPETITION_1', '', null, undefined, 2))) },
};

function curated() {
  const r = (names) => [names.map((n, i) => ({ id: `r${i}`, name: n }))];
  return {
    sortByStoredPosition: [
      r(['b', 'B', 'a', 'A', 'á', 'Á']),
      r(['Team 10', 'Team 9', 'Team 1', 'team 2']),
      r(['रोहित', 'आरव', 'Rohit', 'aarav', 'ओम']),
      r(['Rohit Patil', 'Rohit  Patil', 'RohitPatil', 'Rohit-Patil', 'Rohit_Patil']),
      r(['', ' ', 'a', '1', '-']),
    ],
  };
}

const counts = { buildIdentity: { committed: 1000 }, toCompetitionTypeSlug: { committed: 200, full: 5000 }, toCompetitionTypeDisplay: { committed: 200, full: 5000 } };

module.exports = { name: 'runningOrder', operations, curated, counts };
