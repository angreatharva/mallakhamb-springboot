'use strict';
/**
 * Golden vectors for Competition II/III qualification (new since e364596):
 * apparatus finals (top 10, at most 2 per team, a tie at the cut waits for a
 * draw) and the all-round per age group (summed apparatus, then base, 4-judge
 * average, 4-judge average with the Chief, then the draw order; the last
 * fallback is playerId localeCompare).
 */
const { fc, PLAYER_IDS, TEAM_IDS, name, field } = require('./arb');
const { requireServer } = require('../../lib/server');

const q = requireServer('src/utils/scoring/qualification.util');

/**
 * Ranked rows as the finals receive them. Mostly real standings: scores from a small pool, standard competition
 * ranks (1, 2, 2, 4), so ties land on the cut often; sometimes hostile ranks (gaps, strings, missing).
 */
const rankedRows = fc
  .tuple(
    fc.array(
      fc.record({
        score: fc.constantFrom(9.1, 9.0, 8.95, 8.9, 8.8, 8.75, 8.7),
        teamId: fc.oneof({ weight: 8, arbitrary: fc.constantFrom(...TEAM_IDS.slice(0, 5)) }, { weight: 1, arbitrary: fc.constantFrom(null, undefined) }),
        playerName: name,
        hostileRank: fc.oneof({ weight: 12, arbitrary: fc.constant(null) }, { weight: 1, arbitrary: fc.constantFrom(undefined, '3', 0, 14) }),
      }),
      { maxLength: 18 },
    ),
    fc.boolean(),
  )
  .map(([rows, shuffle]) => {
    const sorted = [...rows].sort((a, b) => b.score - a.score);
    let rank = 0;
    const ranked = sorted.map((r, i) => {
      if (i === 0 || r.score !== sorted[i - 1].score) rank = i + 1;
      const row = { rank: r.hostileRank === null ? rank : r.hostileRank, teamId: r.teamId, finalScore: r.score, playerName: r.playerName };
      if (row.rank === undefined) delete row.rank;
      return row;
    });
    return shuffle ? ranked.reverse() : ranked; // apparatusFinal sorts by rank itself
  })
  .chain((rows) => fc.shuffledSubarray(PLAYER_IDS, { minLength: rows.length, maxLength: rows.length }).map((ids) => rows.map((r, i) => ({ ...r, playerId: i % 7 === 3 ? { _id: ids[i] } : ids[i] }))));

const finalsOpts = (rows) =>
  fc.record(
    {
      size: fc.oneof({ weight: 2, arbitrary: fc.constant(undefined) }, { weight: 4, arbitrary: fc.integer({ min: 1, max: 6 }) }, { weight: 1, arbitrary: fc.integer({ min: 0, max: 12 }) }),
      teamCap: fc.oneof({ weight: 3, arbitrary: fc.constant(undefined) }, { weight: 2, arbitrary: fc.integer({ min: 0, max: 3 }) }),
      withdrawn: fc.subarray(rows.map((r) => String(r.playerId?._id ?? r.playerId)), { maxLength: Math.min(3, rows.length) }).map((ids) => new Set(ids)),
    },
    { requiredKeys: [] },
  );

/** Per-apparatus rows for one age group, the same athletes across apparatus, plus a draw order. */
const allRoundInput = fc
  .tuple(field(8), field(8), field(8))
  .chain(([pole, rope, hanging]) => {
    const ids = [...new Set([...pole, ...rope, ...hanging].map((p) => p.playerId))];
    return fc.tuple(
      fc.constant({ 'Pole Mallakhamb': pole, 'Rope Mallakhamb': rope, 'Hanging Mallakhamb': hanging }),
      fc.record(
        {
          size: fc.oneof(fc.constant(undefined), fc.integer({ min: 0, max: 4 })),
          teamCap: fc.oneof(fc.constant(undefined), fc.integer({ min: 0, max: 2 })),
          withdrawn: fc.subarray(ids, { maxLength: Math.min(2, ids.length) }).map((x) => new Set(x)),
          drawOrder: fc.shuffledSubarray(ids, { maxLength: ids.length }),
        },
        { requiredKeys: [] },
      ),
    );
  });

const operations = {
  apparatusFinal: { run: (rows, opts) => q.apparatusFinal(rows, opts), args: rankedRows.chain((rows) => fc.tuple(fc.constant(rows), fc.oneof(fc.constant(undefined), finalsOpts(rows)))) },
  allRoundAgeGroup: { run: (rows, opts) => q.allRoundAgeGroup(rows, opts), args: allRoundInput },
};

function curated() {
  const row = (id, rank, teamId, finalScore = 9) => ({ playerId: id, rank, teamId, finalScore, playerName: id });
  return {
    apparatusFinal: [
      [Array.from({ length: 12 }, (_, i) => row(`p${i}`, i + 1, `t${i % 6}`)), undefined],
      [Array.from({ length: 12 }, (_, i) => row(`p${i}`, i < 9 ? i + 1 : 10, `t${i}`)), undefined],
      [[row('a', 1, 't'), row('b', 2, 't'), row('c', 3, 't'), row('d', 4, 'u')], { size: 2, teamCap: 2 }],
      [[], undefined],
      [null, { withdrawn: new Set(['a']) }],
    ],
    allRoundAgeGroup: [[{}, undefined], [null, undefined]],
  };
}

const counts = { apparatusFinal: { committed: 1000, full: 50000 }, allRoundAgeGroup: { committed: 400, full: 20000 } };

module.exports = { name: 'qualification', operations, curated, counts };
