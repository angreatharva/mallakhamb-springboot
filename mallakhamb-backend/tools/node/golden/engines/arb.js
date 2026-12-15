'use strict';
/**
 * Shared input generators for the golden vectors. Biased toward the cases
 * that break ports: equal scores, ties at every cascade step, float noise,
 * missing slips, strings where numbers are expected, and names that sort
 * differently under ICU collation than by code point.
 */
const fc = require('fast-check');

const APPARATUS = ['Pole Mallakhamb', 'Hanging Mallakhamb', 'Rope Mallakhamb'];
const COMPETITION_TYPES = ['Competition I', 'Competition II', 'Competition III', 'competition_1', 'competition_2', 'competition_3'];

const maybe = (arb, w = 8) =>
  fc.oneof({ weight: w, arbitrary: arb }, { weight: 1, arbitrary: fc.constant(undefined) }, { weight: 1, arbitrary: fc.constant(null) });

/** Two-decimal marks from a small pool, so equal values are common. */
const pooledMark = (pool) => fc.constantFrom(...pool);
const markPool = fc.uniqueArray(fc.integer({ min: 600, max: 1000 }).map((i) => i / 100), { minLength: 1, maxLength: 4 });

/** Times in the forms stored on score sheets. */
const time = fc.oneof(
  { weight: 4, arbitrary: fc.integer({ min: 40, max: 110 }) },
  { weight: 3, arbitrary: fc.tuple(fc.integer({ min: 0, max: 2 }), fc.integer({ min: 0, max: 59 })).map(([m, s]) => `${m}:${String(s).padStart(2, '0')}`) },
  { weight: 1, arbitrary: fc.integer({ min: 40, max: 110 }).map((s) => `${s}`) },
  { weight: 1, arbitrary: fc.constantFrom('', ' ', '1::5', '0:1:30', 'x', '1:30.5', null, undefined, NaN, '1:2:3:4') },
);

/** Names: Latin with mixed case and spacing, diacritics, and Devanagari (ICU collation, not code points). */
const name = fc.oneof(
  { weight: 6, arbitrary: fc.constantFrom('Aarav', 'aarav', 'Aditya', 'Om', 'om', 'Zoya', 'Ishaan', 'Īra', 'Éva', 'Rohit Patil', 'Rohit  Patil', 'rohit patil', 'Sai-Krishna', 'Sai Krishna', 'Z', 'a', 'B', '10', '9', 'Team 10', 'Team 9') },
  { weight: 2, arbitrary: fc.constantFrom('आरव', 'ओम', 'साई', 'रोहित', 'झोया', 'अदिती') },
  { weight: 1, arbitrary: fc.string({ minLength: 0, maxLength: 6 }) },
);

const PLAYER_IDS = Array.from({ length: 40 }, (_, i) => `665f1c2e9b1e8a00123456${String(i).padStart(2, '0')}`);
const TEAM_IDS = Array.from({ length: 8 }, (_, i) => `775f1c2e9b1e8a00aaaaaa${String(i).padStart(2, '0')}`);

/**
 * One scored athlete row, as rankings and tie-breaks receive it. Marks, finals and times come from small pools
 * shared across the field, so ties happen at every step. `fixedSize` (a category's panel) is used most of the time.
 * Leaving the Senior Judge's mark off the sheet while a Chief score is carried separately is the only way the
 * third 4/5-judge step (average with the Chief) can decide anything; it is generated on purpose.
 */
const scoredPlayer = (pool, finals, playerId, { fixedSize = null, times = null } = {}) =>
  fc
    .record({
      size: fixedSize ? fc.oneof({ weight: 9, arbitrary: fc.constant(fixedSize) }, { weight: 1, arbitrary: fc.constantFrom(3, 4, 5) }) : fc.constantFrom(3, 4, 5),
      declare: fc.oneof({ weight: 6, arbitrary: fc.constant('number') }, { weight: 2, arbitrary: fc.constant('none') }, { weight: 1, arbitrary: fc.constant('string') }),
      marks: fc.array(pooledMark(pool), { minLength: 5, maxLength: 5 }),
      finalScore: fc.oneof({ weight: 8, arbitrary: fc.constantFrom(...finals) }, { weight: 1, arbitrary: fc.constantFrom(undefined, null, '8.5') }),
      time: times ? fc.oneof({ weight: 4, arbitrary: fc.constantFrom(...times) }, { weight: 1, arbitrary: time }) : time,
      chief: fc.oneof({ weight: 6, arbitrary: fc.constant(undefined) }, { weight: 2, arbitrary: pooledMark(pool) }),
      dropSenior: fc.oneof({ weight: 6, arbitrary: fc.constant(false) }, { weight: 1, arbitrary: fc.constant(true) }),
      apparatus: fc.oneof({ weight: 8, arbitrary: fc.constantFrom(...APPARATUS) }, { weight: 1, arbitrary: fc.constantFrom('pole mallakhamb', 'Rope', undefined) }),
      teamId: fc.constantFrom(...TEAM_IDS.slice(0, 4)),
      playerName: name,
    })
    .map((r) => {
      const slots = r.size === 3 ? ['seniorJudge', 'judge1', 'judge2'] : ['seniorJudge', 'judge1', 'judge2', 'judge3', 'judge4'].slice(0, r.size);
      const judgeScores = {};
      slots.forEach((s, i) => { judgeScores[s] = r.marks[i]; });
      if (r.dropSenior) delete judgeScores.seniorJudge;
      const p = { playerId, playerName: r.playerName, teamId: r.teamId, finalScore: r.finalScore, judgeScores, time: r.time, apparatus: r.apparatus };
      if (r.declare === 'number') p.panelSize = r.size;
      if (r.declare === 'string') p.panelSize = String(r.size);
      if (r.chief !== undefined) p[r.dropSenior ? 'seniorJudgeScore' : 'chiefScore'] = r.chief;
      return p;
    });

/** A field of 0..n athletes with distinct ids, drawing finals and marks from small pools (ties at every step). */
const field = (max = 12) =>
  fc
    .tuple(
      markPool,
      fc.uniqueArray(fc.integer({ min: 780, max: 960 }).map((i) => i / 100), { minLength: 1, maxLength: 3 }),
      fc.shuffledSubarray(PLAYER_IDS, { minLength: 0, maxLength: max }),
      fc.constantFrom(3, 4, 5),
      fc.uniqueArray(fc.constantFrom(75, 80, '1:20', '1:15', 82.5), { minLength: 1, maxLength: 2 }),
    )
    .chain(([pool, finals, ids, fixedSize, times]) =>
      ids.length ? fc.tuple(...ids.map((id) => scoredPlayer(pool, finals, id, { fixedSize, times }))) : fc.constant([]));

module.exports = { fc, APPARATUS, COMPETITION_TYPES, PLAYER_IDS, TEAM_IDS, maybe, time, name, field, scoredPlayer, markPool };
