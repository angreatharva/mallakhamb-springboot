'use strict';
/**
 * Golden vectors for age eligibility (COP brackets by gender, the 31 Dec
 * cutoff of the competition's start year) and per-competition custom age
 * groups (new since e364596).
 *
 * Parity traps pinned here: JS `\s` matches Unicode spaces (NBSP, ideographic
 * space) where Java's does not by default; `slice(0, 20)` cuts UTF-16 units
 * (an emoji can be split); `toLowerCase` is locale-independent; `new Date(s)`
 * of a date-only string is UTC, of a date-time string without a zone is
 * local (TZ=UTC here).
 */
const { fc, COMPETITION_TYPES, APPARATUS } = require('./arb');
const { requireServer } = require('../../lib/server');

const cop = requireServer('src/config/cop-rules');
const elig = requireServer('src/utils/data/age-eligibility.util');
const custom = requireServer('src/utils/data/custom-age-groups.util');
const category = requireServer('src/utils/data/category.util');

const gender = fc.oneof({ weight: 8, arbitrary: fc.constantFrom('Male', 'Female') }, { weight: 1, arbitrary: fc.constantFrom('male', '', undefined, null) });
const copGroup = fc.constantFrom(...cop.AGE_GROUPS, 'AllAges');
const label = fc.oneof(
  { weight: 5, arbitrary: fc.constantFrom('Under 8', 'Open', 'Masters 35+', 'U-11', 'Veterans', 'Mini', 'mini', 'MINI', 'Under10', 'Under 10') },
  { weight: 2, arbitrary: fc.constantFrom('  Open   Men ', 'Open Men', 'Open　Men', 'Open\tMen', '', '   ', '<b>x</b>', 'खुला गट', 'Ünder', '😀'.repeat(12), 'A'.repeat(41), 'A'.repeat(40)) },
  { weight: 1, arbitrary: fc.string({ maxLength: 12 }) },
);
const age = fc.oneof(
  { weight: 6, arbitrary: fc.integer({ min: 0, max: 60 }) },
  { weight: 1, arbitrary: fc.constantFrom('', null, undefined, '12', 12.5, -1, 100, 'x', ' 7 ') },
);
const customDef = fc.record(
  { label, minAge: age, maxAge: age, key: fc.oneof({ weight: 6, arbitrary: fc.constant(undefined) }, { weight: 1, arbitrary: fc.constantFrom('CustomOpen', 'CustomOpen', 'Custom', 'Open', 'CustomUnder8') }) },
  { requiredKeys: ['label'] },
);
const customList = fc.oneof({ weight: 8, arbitrary: fc.array(customDef, { maxLength: 4 }) }, { weight: 1, arbitrary: fc.constantFrom(null, undefined, 'x', Array.from({ length: 21 }, (_, i) => ({ label: `G${i}` }))) });

/** A valid custom list (keys assigned by Node itself), for the functions that take one. */
const validCustom = fc
  .array(fc.record({ label: fc.constantFrom('Under 8', 'Open', 'Masters', 'Mini', 'Veterans'), minAge: fc.integer({ min: 0, max: 30 }), maxAge: fc.oneof(fc.integer({ min: 5, max: 70 }), fc.constant(null)) }), { maxLength: 3 })
  .map((list) => {
    const seen = new Set();
    const unique = list.filter((d) => !seen.has(d.label) && seen.add(d.label)).map((d) => ({ ...d, maxAge: d.maxAge !== null && d.maxAge < d.minAge ? d.minAge : d.maxAge }));
    try {
      return custom.normalizeCustomAgeGroups(unique);
    } catch {
      return [];
    }
  });

const dob = fc.oneof(
  { weight: 5, arbitrary: fc.tuple(fc.integer({ min: 1960, max: 2022 }), fc.integer({ min: 1, max: 12 }), fc.integer({ min: 1, max: 28 })).map(([y, m, d]) => `${y}-${String(m).padStart(2, '0')}-${String(d).padStart(2, '0')}`) },
  { weight: 2, arbitrary: fc.integer({ min: Date.UTC(1960, 0, 1), max: Date.UTC(2022, 11, 31) }).map((ms) => new Date(ms)) },
  { weight: 1, arbitrary: fc.constantFrom('2014-12-31T23:59:59', '2014-12-31T23:59:59+05:30', '2015-01-01', '31/12/2014', '', null, undefined, 'x', '2014') },
);
const startDate = fc.oneof(
  { weight: 5, arbitrary: fc.constantFrom('2026-12-12', '2027-01-03', '2026-12-31T23:30:00+05:30', '2026-12-31T20:00:00Z') },
  { weight: 1, arbitrary: fc.constantFrom(null, undefined, '', 'x') },
);
const competition = fc.oneof(
  { weight: 1, arbitrary: fc.constant(null) },
  {
    weight: 6,
    arbitrary: fc.record(
      {
        startDate,
        customAgeGroups: validCustom,
        competitionTypes: fc.subarray(['competition_1', 'competition_2', 'competition_3']),
        perAgeGroupFinals: fc.constantFrom(true, false, undefined),
        legacyFinals: fc.constantFrom(true, undefined),
        ageGroups: fc.array(fc.record({ gender: fc.constantFrom('Male', 'Female'), ageGroup: copGroup }), { maxLength: 5 }),
      },
      { requiredKeys: [] },
    ),
  },
);

/** checkAgeGroup's argument, with ageGroup drawn from COP brackets and the competition's own custom keys. */
const checkArgs = competition.chain((comp) => {
  const keys = (comp?.customAgeGroups || []).map((d) => d.key);
  return fc.record(
    {
      dateOfBirth: dob,
      gender,
      ageGroup: fc.oneof({ weight: 5, arbitrary: copGroup }, { weight: keys.length ? 3 : 0, arbitrary: keys.length ? fc.constantFrom(...keys) : fc.constant('x') }, { weight: 1, arbitrary: fc.constantFrom('', 'CustomNope', undefined) }),
      competition: fc.constant(comp),
      cutoffYear: fc.oneof({ weight: 4, arbitrary: fc.constant(undefined) }, { weight: 1, arbitrary: fc.constantFrom(2026, 2027, null, '2026', 2026.5) }),
    },
    { requiredKeys: ['dateOfBirth', 'gender', 'ageGroup'] },
  ).map((a) => [a]);
});

const operations = {
  checkAgeGroup: { run: (a) => elig.checkAgeGroup(a), args: checkArgs },
  eligibleAgeGroups: {
    run: (a, g, offered, c) => cop.eligibleAgeGroups(a, g, offered, c),
    args: fc.tuple(age, gender, fc.oneof(fc.constant(undefined), fc.subarray([...cop.AGE_GROUPS, 'CustomOpen'])), validCustom),
  },
  normalizeCustomAgeGroups: { run: (list) => custom.normalizeCustomAgeGroups(list), args: fc.tuple(customList) },
  ageGroupRange: { run: (g, c) => cop.ageGroupRange(g, c), args: validCustom.chain((c) => fc.tuple(fc.oneof(copGroup, fc.constantFrom(...c.map((d) => d.key), 'CustomNope', '')), fc.constant(c))) },
  ageGroupLabel: { run: (g, c) => cop.ageGroupLabel(g, c), args: validCustom.chain((c) => fc.tuple(fc.oneof(copGroup, fc.constantFrom(...c.map((d) => d.key), 'CustomUnder8x2', 'Custom10Open', 'CustomAbc12Def', '', null)), fc.constant(c))) },
  sortAgeGroups: { run: (gs, c) => cop.sortAgeGroups(gs, c), args: validCustom.chain((c) => fc.tuple(fc.shuffledSubarray([...cop.AGE_GROUPS, ...c.map((d) => d.key), 'CustomNope']), fc.constant(c))) },
  customAgeGroupKey: { run: (l, taken) => cop.customAgeGroupKey(l, taken), args: fc.tuple(label, fc.subarray(['CustomOpen', 'CustomOpenx2', 'CustomGroup', 'CustomUnder8'])) },
  ageOnCutoff: { run: (d, y) => cop.ageOnCutoff(d, y), args: fc.tuple(dob, fc.oneof(fc.constantFrom(2026, 2027), fc.constantFrom(null, '2026', 2026.5))) },
  lowestAgeGroup: { run: (a, g) => cop.lowestAgeGroup(a, g), args: fc.tuple(age, gender) },
  ageCutoffYear: { run: (c) => cop.ageCutoffYear(c), args: fc.tuple(competition) },
  categoryAgeGroups: { run: (c, g) => category.categoryAgeGroups(c, g), args: fc.tuple(competition, fc.oneof(gender, fc.constant(undefined))) },
  entryInCompetition: {
    run: (e, t, a) => category.entryInCompetition(e, t, a),
    args: fc.tuple(
      // padded and blank names too: apparatus.util.js's toList trims and drops them (a parity trap)
      fc.record({ apparatus: fc.oneof(fc.subarray(APPARATUS), fc.constantFrom('Pole Mallakhamb', ' Pole Mallakhamb ', null, undefined, '', '  ', [' Rope Mallakhamb ', ''], ['	Hanging Mallakhamb', 7]), fc.dictionary(fc.constantFrom('competition_1', 'competition_2', 'competition_3'), fc.oneof(fc.subarray(APPARATUS), fc.constantFrom(' Rope Mallakhamb ', [' Pole Mallakhamb', ' '])))) }, { requiredKeys: [] }),
      fc.oneof(fc.constantFrom(...COMPETITION_TYPES), fc.constantFrom(undefined, '')),
      fc.oneof(fc.constant(null), fc.constantFrom(...APPARATUS)),
    ),
  },
};

function curated() {
  const comp = { startDate: '2026-12-12', customAgeGroups: [{ key: 'CustomOpen', label: 'Open', minAge: 15, maxAge: null }] };
  return {
    checkAgeGroup: [
      [{ dateOfBirth: '2016-12-31', gender: 'Male', ageGroup: 'Under10', competition: { startDate: '2026-12-12' } }],
      [{ dateOfBirth: '2016-01-01', gender: 'Male', ageGroup: 'Under10', competition: { startDate: '2027-01-03' } }],
      [{ dateOfBirth: '2009-06-01', gender: 'Female', ageGroup: 'Under16', competition: null, cutoffYear: 2026 }],
      [{ dateOfBirth: '2009-06-01', gender: 'Male', ageGroup: 'CustomOpen', competition: comp }],
      [{ dateOfBirth: '2015-06-01', gender: 'Male', ageGroup: 'CustomOpen', competition: comp }],
      [{ dateOfBirth: '2015-06-01', gender: 'Male', ageGroup: 'Under10' }],
    ],
    normalizeCustomAgeGroups: [
      [[{ label: 'Open' }, { label: 'open' }]],
      [[{ label: 'Open', key: 'CustomOpen' }, { label: 'Open 2', key: 'CustomOpen' }]],
      [[{ label: 'Open' }, { label: 'Open!' }, { label: 'Open?' }]],
      [[{ label: 'Kids', minAge: 12, maxAge: 8 }]],
      [[{ label: '😀'.repeat(12) }]],
    ],
  };
}

const counts = { checkAgeGroup: { committed: 2000 }, categoryAgeGroups: { committed: 1000 } };

module.exports = { name: 'eligibility', operations, curated, counts };
