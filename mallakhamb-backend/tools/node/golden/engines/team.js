'use strict';
/**
 * Golden vectors for the team championship: squad sizes 4/6 (best 3/5 per
 * apparatus count), per-apparatus subtotals rounded with toFixed(3), and the
 * apparatus order, which is localeCompare (ICU), not code-point order.
 */
const { fc, APPARATUS, maybe, TEAM_IDS, PLAYER_IDS } = require('./arb');
const { requireServer } = require('../../lib/server');

const team = requireServer('src/utils/scoring/team-championship.util');

const teamSize = fc.oneof({ weight: 6, arbitrary: fc.constantFrom(4, 6) }, { weight: 2, arbitrary: fc.constantFrom(undefined, null, '4', '6', 5, 0, 'x') });
const apparatusKey = fc.oneof({ weight: 8, arbitrary: fc.constantFrom(...APPARATUS) }, { weight: 1, arbitrary: fc.constantFrom('pole mallakhamb', 'Rope', 'b', 'B', 'a', undefined, '') });
const finalScore = fc.oneof(
  { weight: 6, arbitrary: fc.integer({ min: 600, max: 1000 }).map((i) => i / 100) },
  { weight: 2, arbitrary: fc.integer({ min: 6000, max: 10000 }).map((i) => i / 1000) },
  { weight: 1, arbitrary: fc.constantFrom(8.1255, 8.0005, 1.0005, '8.5', null, undefined, 0) },
);
const performance = fc.record({ apparatus: apparatusKey, finalScore, playerId: fc.constantFrom(...PLAYER_IDS.slice(0, 12)) }, { requiredKeys: ['apparatus', 'finalScore'] });
const teamArb = fc.record({ teamId: fc.constantFrom(...TEAM_IDS), maxTeamSize: teamSize, performances: fc.array(performance, { maxLength: 14 }) }, { requiredKeys: ['teamId', 'performances'] });

const entry = fc.record({
  gender: fc.constantFrom('Male', 'Female'),
  ageGroup: fc.constantFrom('Under12', 'Under14', 'AllAges'),
  player: fc.oneof(fc.constantFrom(...PLAYER_IDS.slice(0, 8)), fc.constantFrom(...PLAYER_IDS.slice(0, 8)).map((id) => ({ _id: id }))),
});

const operations = {
  scoreTeam: { run: (t) => team.scoreTeam(t), args: fc.tuple(maybe(teamArb, 20)) },
  rankTeamChampionship: { run: (ts) => team.rankTeamChampionship(ts), args: fc.tuple(fc.array(teamArb, { maxLength: 6 })) },
  countedScoresFor: { run: (s) => team.countedScoresFor(s), args: fc.tuple(teamSize) },
  hasRoomInSquad: {
    run: (max, entries, gender, ageGroup, exclude) => team.hasRoomInSquad(max, entries, gender, ageGroup, exclude),
    args: fc.oneof(
      { weight: 1, arbitrary: fc.tuple(teamSize, fc.array(entry, { maxLength: 8 }), fc.constantFrom('Male', 'Female'), fc.constantFrom('Under12', 'Under14'), fc.oneof(fc.constant(undefined), fc.constant(null), fc.constantFrom(...PLAYER_IDS.slice(0, 8)))) },
      // squads that fill the asked category to its size, the excluded player (a re-entry) often among them
      {
        weight: 1,
        arbitrary: fc.tuple(teamSize, fc.constantFrom('Male', 'Female'), fc.constantFrom('Under12', 'Under14'), fc.integer({ min: 2, max: 7 }), fc.array(entry, { maxLength: 3 }))
          .chain(([size, gender, ageGroup, n, others]) => fc.tuple(
            fc.constant(size),
            fc.shuffledSubarray(PLAYER_IDS.slice(0, 8), { minLength: n, maxLength: n })
              .map((ids) => [...ids.map((id, i) => ({ gender, ageGroup, player: i % 3 === 1 ? { _id: id } : id })), ...others]),
            fc.constant(gender),
            fc.constant(ageGroup),
            fc.oneof(fc.constant(undefined), fc.constant(null), fc.constantFrom(...PLAYER_IDS.slice(0, 8))),
          )),
      },
    ),
  },
};

function curated() {
  return {
    scoreTeam: [
      [{ maxTeamSize: 6, performances: [8.1, 8.2, 8.3, 8.4, 8.5, 8.6].map((s) => ({ apparatus: 'Pole Mallakhamb', finalScore: s })) }],
      [{ maxTeamSize: 4, performances: [{ apparatus: 'b', finalScore: 1 }, { apparatus: 'B', finalScore: 1 }, { apparatus: 'a', finalScore: 1 }, { apparatus: 'A', finalScore: 1 }] }],
      [{ maxTeamSize: 6, performances: [{ apparatus: 'Rope Mallakhamb', finalScore: 1.0005 }, { apparatus: 'Rope Mallakhamb', finalScore: 8.1255 }] }],
      [null],
    ],
    rankTeamChampionship: [[[]], [[{ teamId: 'a', performances: [] }, { teamId: 'b', performances: [] }]]],
  };
}

const counts = { scoreTeam: { committed: 1000 }, rankTeamChampionship: { committed: 400, full: 50000 } };

module.exports = { name: 'team', operations, curated, counts };
