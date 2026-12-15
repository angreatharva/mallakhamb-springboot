'use strict';
/**
 * Golden vectors for ranking and the tie-break cascade (COP §1.12): 3-judge
 * panels by time, then a lucky draw; 4/5-judge panels by base score, 4-judge
 * average, 4-judge average with the Chief, then a lucky draw. Draws are inputs.
 *
 * Note for the Java port: applyTieBreaker sorts with a comparator that is not
 * guaranteed transitive across mixed panel sizes, so the output order is V8's
 * TimSort on that comparator. These vectors pin it.
 */
const { fc, COMPETITION_TYPES, field, scoredPlayer, markPool } = require('./arb');
const { requireServer } = require('../../lib/server');

const tb = requireServer('src/utils/scoring/tie-breaker.util');
const ranking = requireServer('src/utils/scoring/ranking.util');

const type = fc.oneof({ weight: 6, arbitrary: fc.constant(undefined) }, { weight: 2, arbitrary: fc.constantFrom(...COMPETITION_TYPES) });

/** Draws for the tie groups that actually wait for one (computed by Node, then permuted), plus some that match nothing. */
const withDraws = (players) => {
  const waiting = new Map();
  for (const p of tb.applyTieBreaker(players)) {
    const info = p.tieBreakInfo;
    if (info && info.awaitingLuckyDraw && info.tieGroupKey) waiting.set(info.tieGroupKey, info.tieGroupKey.split(','));
  }
  const groups = [...waiting.values()];
  const real = groups.length ? fc.tuple(...groups.map((ids) => fc.shuffledSubarray(ids, { minLength: ids.length, maxLength: ids.length }))) : fc.constant([]);
  return fc.tuple(real, fc.boolean(), fc.boolean()).map(([orders, includeAll, junk]) => {
    const draws = (includeAll ? orders : orders.slice(0, Math.ceil(orders.length / 2))).map((order) => ({ order, apparatus: players.find((p) => p.playerId === order[0])?.apparatus }));
    if (junk) draws.push({ order: ['nobody', 'nobody'] }, { order: players.slice(0, 2).map((p) => p.playerId).concat(['extra']) });
    return draws;
  });
};

const fieldWithDraws = field().chain((players) => fc.tuple(fc.constant(players), type, withDraws(players)));
const pair = fc.tuple(markPool, fc.uniqueArray(fc.integer({ min: 780, max: 960 }).map((i) => i / 100), { minLength: 1, maxLength: 2 })).chain(([pool, finals]) =>
  fc.tuple(scoredPlayer(pool, finals, 'a'), scoredPlayer(pool, finals, 'b'), type));
const teams = fc.array(fc.record({ teamId: fc.string({ maxLength: 4 }), totalScore: fc.oneof(fc.constantFrom(40.5, 40.55, 41, 0), fc.integer({ min: 0, max: 5000 }).map((i) => i / 100), fc.constantFrom(undefined, null)) }, { requiredKeys: ['teamId'] }), { maxLength: 10 });

function curated() {
  const p = (id, finalScore, judgeScores, extra = {}) => ({ playerId: id, finalScore, judgeScores, ...extra });
  const three = { seniorJudge: 8.5, judge1: 8.4, judge2: 8.6 };
  const five = { seniorJudge: 8.6, judge1: 8.4, judge2: 8.5, judge3: 8.5, judge4: 8.7 };
  // Step 3 (4-judge average with the Chief) decides only when base score and 4-judge average are equal but the
  // Senior marks differ: middle-two 8.4 + Senior 8.6 vs middle-two 8.6 + Senior 8.4, both 4-judge means 8.5.
  const stepThreeA = { seniorJudge: 8.6, judge1: 8.0, judge2: 8.4, judge3: 8.4, judge4: 9.2 };
  const stepThreeB = { seniorJudge: 8.4, judge1: 7.6, judge2: 8.6, judge3: 8.6, judge4: 9.2 };
  // Same idea on a 4-judge panel (the Senior counts in the pool of four).
  const fourA = { seniorJudge: 8.6, judge1: 8.0, judge2: 8.4, judge3: 9.0 };
  const fourB = { seniorJudge: 8.4, judge1: 7.8, judge2: 8.6, judge3: 9.2 };
  const pairs = [
    [p('a', 8.5, stepThreeA, { panelSize: 5 }), p('b', 8.5, stepThreeB, { panelSize: 5 })],
    [p('a', 8.5, stepThreeB, { panelSize: 5 }), p('b', 8.5, stepThreeA, { panelSize: 5 })],
    [p('a', 8.5, fourA, { panelSize: 4 }), p('b', 8.5, fourB, { panelSize: 4 })],
    [p('a', 8.5, stepThreeA), p('b', 8.5, stepThreeA)],
    [p('a', 8.5, three, { time: '1:20' }), p('b', 8.5, three, { time: 80 })],
    [p('a', 8.5000001, five), p('b', 8.5, five)],
    [p('a', 8.500002, five), p('b', 8.5, five)],
  ];
  return {
    determineTieBreakerWinner: pairs.map(([a, b]) => [a, b, undefined]),
    areTied: pairs.map(([a, b]) => [a, b, undefined]),
    applyTieBreaker: [
      [[p('c', 8.5, stepThreeB, { panelSize: 5 }), p('a', 8.5, stepThreeA, { panelSize: 5 }), p('b', 8.5, stepThreeA, { panelSize: 5 })], undefined, undefined],
      [[p('a', 8.5, fourA, { panelSize: 4 }), p('b', 8.5, fourB, { panelSize: 4 })], undefined, undefined],
      [[p('x', 8.5, three, { panelSize: 3, time: '1:20' }), p('y', 8.5, three, { panelSize: 3, time: '1:15' })], undefined, undefined],
      [[p('x', 8.5, three, { panelSize: 3, time: 80 }), p('y', 8.5, three, { panelSize: 3, time: '1:20' })], undefined, { draws: [{ order: ['y', 'x'] }] }],
      [[p('x', 8.5, five, { panelSize: 5 }), p('y', 8.5, { ...five, judge4: 8.6 }, { panelSize: 5 })], 'Competition I', undefined],
      [[p('x', 8.5, five, { panelSize: 5 }), p('y', 8.5, five, { panelSize: 5 }), p('z', 8.5, three, { panelSize: 3, time: 80 })], undefined, undefined],
      [[], undefined, undefined],
    ],
  };
}

const operations = {
  applyTieBreaker: { run: (players, t, opts) => tb.applyTieBreaker(players, t, opts), args: fieldWithDraws.map(([pl, t, draws]) => [pl, t, { draws }]) },
  calculateIndividualRankings: { run: (players, t, opts) => ranking.calculateIndividualRankings(players, t, opts), args: fieldWithDraws.map(([pl, t, draws]) => [pl, t, { draws }]) },
  calculateIndividualRankingsByApparatus: { run: (players, t, opts) => ranking.calculateIndividualRankingsByApparatus(players, t, opts), args: fieldWithDraws.map(([pl, t, draws]) => [pl, t, { draws }]) },
  determineTieBreakerWinner: { run: (a, b, t) => tb.determineTieBreakerWinner(a, b, t), args: pair },
  areTied: { run: (a, b, t) => tb.areTied(a, b, t), args: pair },
  calculateTeamRankings: { run: (t) => ranking.calculateTeamRankings(t), args: fc.tuple(teams) },
  timeInSeconds: { run: (p) => tb.timeInSeconds(p), args: fc.tuple(require('./arb').time.map((t) => ({ time: t }))) },
  panelSizeOf: { run: (p) => tb.panelSizeOf(p), args: pair.map(([a]) => [a]) },
};

/** List-heavy operations commit fewer cases (file size); the full set covers the rest. */
const counts = { applyTieBreaker: { committed: 400, full: 50000 }, calculateIndividualRankings: { committed: 400, full: 50000 }, calculateIndividualRankingsByApparatus: { committed: 400, full: 50000 } };

module.exports = { name: 'ranking', operations, curated, counts };
