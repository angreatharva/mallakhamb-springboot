'use strict';
/**
 * Golden vectors for the scoring engine (COP cop-2022-11).
 *
 * Operations are the pure functions the Java `engines.scoring` package must
 * reproduce exactly. Inputs mix realistic panels (marks close together, so the
 * tolerance tiers and toFixed ties are hit often) with hostile ones (missing
 * slips, null, strings, float noise), the way stored documents and request
 * bodies actually arrive.
 */
const fc = require('fast-check');
const { requireServer, silentLogger } = require('../../lib/server');

const { calculateIndividualScore } = requireServer('src/utils/scoring/calculation.util');
const CalculationService = requireServer('src/services/scoring/calculation.service');
const cop = requireServer('src/config/cop-rules');

const service = new CalculationService(silentLogger);

// ---------------------------------------------------------------- arbitraries

/** A judge's slip total as it is stored: grid values, float noise, raw doubles, 0 for "no slip". */
const mark = fc.oneof(
  { weight: 5, arbitrary: fc.integer({ min: 0, max: 1000 }).map((i) => Number((i / 100).toFixed(2))) },
  { weight: 3, arbitrary: fc.integer({ min: 0, max: 200 }).map((i) => i * 0.05) },
  { weight: 2, arbitrary: fc.tuple(fc.integer({ min: 0, max: 30 }), fc.integer({ min: 0, max: 16 }), fc.integer({ min: 0, max: 60 })).map(([d, c, e]) => d * 0.2 + c * 0.1 + e * 0.1) },
  { weight: 1, arbitrary: fc.double({ min: 0, max: 10, noNaN: true }) },
  { weight: 1, arbitrary: fc.constant(0) },
);

const maybe = (arb) => fc.oneof({ weight: 8, arbitrary: arb }, { weight: 1, arbitrary: fc.constant(undefined) }, { weight: 1, arbitrary: fc.constant(null) });

/** Marks around a centre, so execution averages and the Chief land near tolerance edges. */
const near = (centre) => fc.integer({ min: -40, max: 40 }).map((d) => Math.max(0, Number((centre + d * 0.05).toFixed(2))));

const SLOTS = ['seniorJudge', 'judge1', 'judge2', 'judge3', 'judge4', 'judge5'];

/** A panel of 3, 4 or 5 filled the way the app fills it, with marks close together. */
const realisticPanel = fc
  .tuple(fc.constantFrom(3, 4, 5), fc.integer({ min: 100, max: 1000 }).map((i) => i / 100))
  .chain(([size, centre]) => {
    const filled = size === 3 ? ['seniorJudge', 'judge1', 'judge2'] : SLOTS.slice(0, size);
    return fc.tuple(fc.constant(size), fc.tuple(...filled.map(() => near(centre)))).map(([s, marks]) => {
      const scores = {};
      filled.forEach((slot, i) => { scores[slot] = marks[i]; });
      return { size: s, scores };
    });
  });

const anyPanel = fc.record(Object.fromEntries(SLOTS.map((s) => [s, maybe(mark)])), { requiredKeys: [] });

const panelSizeArg = fc.oneof(
  { weight: 4, arbitrary: fc.constant(undefined) },
  { weight: 6, arbitrary: fc.constantFrom(3, 4, 5) },
  { weight: 1, arbitrary: fc.constantFrom(0, 2, 6, null) },
);

const judgeScoresArgs = fc.oneof(
  { weight: 6, arbitrary: realisticPanel.chain(({ size, scores }) => fc.tuple(fc.constant(scores), fc.oneof(fc.constant(size), fc.constant(undefined)))) },
  { weight: 3, arbitrary: fc.tuple(anyPanel, panelSizeArg) },
  { weight: 1, arbitrary: fc.tuple(fc.constantFrom(null, undefined), panelSizeArg) },
);

const deductionValue = fc.oneof(
  { weight: 5, arbitrary: fc.integer({ min: 0, max: 30 }).map((i) => Number((i / 10).toFixed(1))) },
  { weight: 2, arbitrary: fc.integer({ min: 0, max: 300 }).map((i) => i * 0.01) },
  { weight: 1, arbitrary: fc.integer({ min: 0, max: 30 }).map((i) => String(i / 10)) },
  { weight: 1, arbitrary: fc.constantFrom('', 'abc', -0.5, '0.25', ' 1 ') },
  { weight: 1, arbitrary: fc.constantFrom(undefined, null) },
);

const time = fc.oneof(
  { weight: 4, arbitrary: fc.integer({ min: 0, max: 200 }) },
  { weight: 3, arbitrary: fc.tuple(fc.integer({ min: 0, max: 3 }), fc.integer({ min: 0, max: 59 })).map(([m, s]) => `${m}:${String(s).padStart(2, '0')}`) },
  { weight: 1, arbitrary: fc.tuple(fc.integer({ min: 0, max: 3 }), fc.integer({ min: 0, max: 99 })).map(([m, s]) => `${m}:${s}`) },
  { weight: 1, arbitrary: fc.integer({ min: 0, max: 200 }).map(String) },
  { weight: 1, arbitrary: fc.double({ min: -10, max: 200, noNaN: true }) },
  { weight: 1, arbitrary: fc.constantFrom('', ':', '1:', ':30', 'abc', '1:05:00', '01:30', ' 90', '90.5', null, undefined, -5) },
);

const maxTime = fc.oneof({ weight: 8, arbitrary: fc.constant(undefined) }, { weight: 2, arbitrary: fc.integer({ min: 30, max: 180 }) });

const averageForTolerance = fc.oneof(
  fc.double({ min: 0, max: 10, noNaN: true }),
  fc.integer({ min: 0, max: 1000 }).map((i) => i / 100),
  fc.integer({ min: 0, max: 1000 }).chain((i) => fc.constantFrom(i / 100 - 1e-9, i / 100 + 1e-9, i / 100 - 0.005, i / 100 + 0.005)),
  fc.constantFrom('8.5', '', null, undefined, NaN, -1, 11),
);

// ---------------------------------------------------------------- curated cases

/** Hand-picked edges, always included in the committed set before the generated ones. */
function curated() {
  const tiers = cop.TOLERANCE_TIERS || [];
  const tierEdges = tiers.flatMap((t) => [t.minAverage - 0.01, t.minAverage - 0.005, t.minAverage, t.minAverage + 0.004999, t.minAverage + 0.005]);
  return {
    calculateIndividualScore: [
      [{ seniorJudge: 8.5, judge1: 8.4, judge2: 8.6 }, 3],
      [{ seniorJudge: 8.5, judge1: 8.4, judge2: 8.6 }, undefined],
      [{ seniorJudge: 9.0, judge1: 8.0, judge2: 8.2, judge3: 8.4 }, 4],
      [{ seniorJudge: 9.0, judge1: 8.0, judge2: 8.2, judge3: 8.4, judge4: 8.6 }, 5],
      [{ seniorJudge: 9.45, judge1: 9.0, judge2: 9.0, judge3: 9.0, judge4: 9.0 }, 5],
      [{ seniorJudge: 9.0, judge1: 9.45, judge2: 9.0, judge3: 9.0, judge4: 9.0 }, 5],
      [{ seniorJudge: 0, judge1: 8, judge2: 8, judge3: 8, judge4: 8 }, 5],
      [{ seniorJudge: 8, judge1: 8, judge2: 0, judge3: 8, judge4: 8 }, 5],
      [{ seniorJudge: 8.25, judge1: 8.2, judge2: 8.25 }, 3],
      [{}, undefined],
      [null, 5],
      [undefined, undefined],
      [{ seniorJudge: '8.5', judge1: '8.4', judge2: '8.6' }, 3],
    ],
    calculateFinalScore: [
      [{ averageMarks: 9.225, deduction: 0, otherDeduction: 0 }],
      [{ averageMarks: 9.2255, deduction: 0.1 }],
      [{ averageMarks: 1.0005 }],
      [{ averageMarks: 0.3, deduction: 0.5 }],
      [{ averageMarks: 8.1, deduction: '0.2', otherDeduction: '' }],
      [{ deduction: 1 }],
      [{ averageMarks: 8, deduction: -0.5 }],
    ],
    calculateTimeDeduction: [59, 60, 57, 56, 55, 51, 50, 49, 90, 91, 93, 94, 95, 96, 99, 100, 0, '1:30', '1:31', '0:59', '1:5', '', '1:05:00', 'abc', null, -5, 90.5, 59.5]
      .map((t) => [t])
      .concat([[100, 120], ['2:00', 120], [10, 0]]),
    calculateCompletePlayerScore: [
      [{ playerId: 'p', judgeScores: { seniorJudge: 9.0, judge1: 8.0, judge2: 8.2, judge3: 8.4, judge4: 8.6 }, deduction: 0.2 }, { panelSize: 5 }],
      [{ playerId: 'p', judgeScores: { seniorJudge: 8, judge1: 8 }, finalScore: 7.95 }, {}],
      [{ playerId: 'p', judgeScores: { seniorJudge: 8, judge1: 8 }, finalScore: 7.9555 }, {}],
      [{ playerId: 'p', time: '1:35', judgeScores: { seniorJudge: 8.5, judge1: 8.4, judge2: 8.6 }, panelSize: 3 }, {}],
      [{ playerId: 'p', averageMarks: 7.5, deduction: 0.3 }, {}],
    ],
    getTolerance: tierEdges.concat([0, 10, 9.999999999, 8.999999999999998]).map((x) => [x]),
    getTimeDeduction: [-1, 0, 0.5, 3, 3.0001, 5, 5.5, 9, 9.5, 10, 100, '4', '', null].map((x) => [x]),
  };
}

// ---------------------------------------------------------------- operations

const operations = {
  calculateIndividualScore: {
    run: (scores, panelSize) => calculateIndividualScore(scores, panelSize),
    args: judgeScoresArgs,
  },
  calculateFinalScore: {
    run: (p) => service.calculateFinalScore(p),
    args: fc.tuple(fc.record({ averageMarks: maybe(mark), deduction: deductionValue, otherDeduction: deductionValue }, { requiredKeys: [] })),
  },
  calculateTimeDeduction: {
    run: (t, max) => service.calculateTimeDeduction(t, max),
    args: fc.tuple(time, maxTime),
  },
  calculateCompletePlayerScore: {
    run: (data, options) => service.calculateCompletePlayerScore(data, options),
    args: fc.tuple(
      fc.record(
        {
          playerId: fc.constant('p'),
          judgeScores: judgeScoresArgs.map(([s]) => s),
          panelSize: panelSizeArg,
          time: time,
          deduction: deductionValue,
          otherDeduction: deductionValue,
          averageMarks: maybe(mark),
          finalScore: maybe(mark),
        },
        { requiredKeys: ['playerId'] },
      ),
      fc.record({ panelSize: panelSizeArg, maxTime }, { requiredKeys: [] }),
    ),
  },
  getTolerance: {
    run: (x) => cop.getTolerance(x),
    args: fc.tuple(averageForTolerance),
  },
  getTimeDeduction: {
    run: (x) => cop.getTimeDeduction(x),
    args: fc.tuple(fc.oneof(fc.double({ min: -5, max: 120, noNaN: true }), fc.integer({ min: -5, max: 120 }), fc.integer({ min: 0, max: 1200 }).map((i) => i / 100))),
  },
};

module.exports = { name: 'scoring', operations, curated };
