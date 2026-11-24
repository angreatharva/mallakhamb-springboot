'use strict';
/**
 * Golden vectors for judging panels: the panel size a set of seats makes
 * (3/4/5 evaluators, per apparatus), and the committed panel plan
 * (scripts/seed/panel-plan.json): validation, Competition II's All-ages
 * panels, and the relief panel a finals meet borrows.
 *
 * The plan's judge addresses are replaced by synthetic ones
 * (judgeNN@example.test): the structure is what the engine reads.
 */
const fs = require('node:fs');
const path = require('node:path');
const { fc, APPARATUS } = require('./arb');
const { SERVER, requireServer } = require('../../lib/server');

const seated = requireServer('src/utils/scoring/seated-panel.util');
const plan = requireServer('scripts/lib/panel-plan');

function anonymisedPlan() {
  const real = JSON.parse(fs.readFileSync(path.join(SERVER, 'scripts', 'seed', 'panel-plan.json'), 'utf8'));
  const ids = new Map();
  const anon = (email) => {
    if (!ids.has(email)) ids.set(email, `judge${String(ids.size + 1).padStart(2, '0')}@example.test`);
    return ids.get(email);
  };
  const seats = (s) => Object.fromEntries(Object.entries(s || {}).map(([k, v]) => [k, anon(v)]));
  return {
    place: real.place,
    seats: seats(real.seats),
    panels: real.panels,
    meets: real.meets.map((m) => ({ place: m.place, level: m.level, seats: seats(m.seats), panels: m.panels })),
  };
}
const PLAN = anonymisedPlan();
const PLACES = PLAN.meets.map((m) => m.place);

const SEATS = ['Senior Judge', 'Judge 1', 'Judge 2', 'Judge 3', 'Judge 4', 'Scorer', 'Time Keeper'];
const seatRows = fc.array(
  fc.record({ judgeType: fc.oneof(fc.constantFrom(...SEATS), fc.constantFrom('judge 1', '', undefined)), apparatus: fc.oneof(fc.constantFrom(...APPARATUS), fc.constantFrom(undefined, null)) }, { requiredKeys: [] }),
  { maxLength: 9 },
);

const panelEntry = fc.record({ gender: fc.constantFrom('Male', 'Female'), ageGroup: fc.constantFrom('Under10', 'Under12', 'Under14', 'Under18', 'Above18'), size: fc.oneof({ weight: 8, arbitrary: fc.constantFrom(3, 4, 5) }, { weight: 1, arbitrary: fc.constantFrom(6, '5', 0) }) });
const meetArb = fc.record(
  {
    place: fc.constantFrom('Pune', 'Nashik'),
    panels: fc.oneof({ weight: 8, arbitrary: fc.array(panelEntry, { minLength: 0, maxLength: 7 }) }, { weight: 1, arbitrary: fc.constantFrom(undefined, 'x') }),
    seats: fc.dictionary(fc.constantFrom(...SEATS), fc.constantFrom('judge01@example.test', 'judge02@example.test', 'judge03@example.test', 'judge04@example.test', 'judge05@example.test', 'judge06@example.test'), { maxKeys: 7 }),
  },
  { requiredKeys: ['place'] },
);

/** Plans built by taking a subset of the real meets in a shuffled order (finals relief depends on the order). */
const planArb = fc.shuffledSubarray(PLAN.meets, { minLength: 1 }).map((meets) => ({ ...PLAN, meets }));

const operations = {
  seatedPanelSize: { run: (s, a) => seated.seatedPanelSize(s, a), args: fc.tuple(fc.oneof(seatRows, fc.constantFrom(null, 'x')), fc.oneof(fc.constant(null), fc.constantFrom(...APPARATUS))) },
  sizeFor: { run: (m, g, a) => plan.sizeFor(m, g, a), args: fc.tuple(fc.oneof(fc.constantFrom(...PLAN.meets), meetArb.filter((m) => Array.isArray(m.panels))), fc.constantFrom('Male', 'Female', 'male'), fc.constantFrom('Under10', 'Under14', 'Above18', 'AllAges')) },
  seatsFor: { run: (n) => plan.seatsFor(n), args: fc.tuple(fc.oneof(fc.constantFrom(3, 4, 5), fc.constantFrom(0, 6, '4', undefined))) },
  evaluatorSeats: { run: (n) => plan.evaluatorSeats(n), args: fc.tuple(fc.oneof(fc.constantFrom(3, 4, 5), fc.constantFrom(0, 6, '4', undefined))) },
  withTimeKeeper: { run: (s) => plan.withTimeKeeper(s), args: fc.tuple(fc.oneof(meetArb.map((m) => m.seats), fc.constantFrom(null, undefined))) },
  panelsForType: { run: (m, t) => plan.panelsForType(m, t), args: fc.tuple(fc.constantFrom(...PLAN.meets), fc.constantFrom('competition_1', 'competition_2', 'competition_3', 'Competition II')) },
  finalsPanelSeats: { run: (p, place) => plan.finalsPanelSeats(p, place), args: planArb.chain((p) => fc.tuple(fc.constant(p), fc.oneof({ weight: 8, arbitrary: fc.constantFrom(...p.meets.map((m) => m.place)) }, { weight: 1, arbitrary: fc.constant('Nowhere') }))) },
  planForPlace: { run: (p, place) => plan.planForPlace(p, place), args: fc.tuple(fc.constant(PLAN), fc.oneof(fc.constantFrom(...PLACES), fc.constant('Nowhere'))) },
};

function curated() {
  return {
    finalsPanelSeats: PLACES.map((place) => [PLAN, place]),
    panelsForType: PLAN.meets.map((m) => [m, 'competition_2']),
  };
}

// Each finals case carries a whole plan (~20 meets): few committed, more in the full set.
const counts = { panelsForType: { committed: 200, full: 5000 }, finalsPanelSeats: { committed: 60, full: 5000 }, planForPlace: { committed: 40, full: 1000 }, sizeFor: { committed: 1000 }, seatsFor: { committed: 100, full: 1000 }, evaluatorSeats: { committed: 100, full: 1000 } };

module.exports = { name: 'panel', operations, curated, counts };
