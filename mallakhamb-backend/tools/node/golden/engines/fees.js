'use strict';
/**
 * Golden vectors for entry fees: the fee window (not open / regular / late /
 * closed, on UTC day boundaries), per-player fees with apparatus add-ons, the
 * late fee, team totals that skip already-paid players (team reopen, new
 * since e364596), and the discount code.
 *
 * `at` is always passed explicitly, at and around midnight UTC of the window's
 * edges (±1 ms). Dates arrive as Date objects, ISO strings, date-only strings
 * and local date-times (read in TZ=UTC here).
 */
const { fc, APPARATUS, PLAYER_IDS } = require('./arb');
const { requireServer } = require('../../lib/server');

const fees = requireServer('src/config/payment.config');

const DAY = 86400000;
const BASE = Date.UTC(2026, 11, 1); // 1 Dec 2026

/** A calendar day relative to BASE, in one of the forms the competition document can hold. */
const dayValue = (offset) =>
  fc.oneof(
    { weight: 4, arbitrary: fc.constant(new Date(BASE + offset * DAY)) },
    { weight: 2, arbitrary: fc.constant(new Date(BASE + offset * DAY).toISOString().slice(0, 10)) },
    { weight: 1, arbitrary: fc.constant(new Date(BASE + offset * DAY + 18.5 * 3600000).toISOString()) },
    { weight: 1, arbitrary: fc.constant(`${new Date(BASE + offset * DAY).toISOString().slice(0, 10)}T05:30:00`) },
  );
const maybeDay = (min, max) => fc.oneof({ weight: 6, arbitrary: fc.integer({ min, max }).chain(dayValue) }, { weight: 1, arbitrary: fc.constantFrom(null, undefined, '', 'x') });

const feeAmount = fc.oneof({ weight: 6, arbitrary: fc.constantFrom(0, 100, 150, 250, 300, 499.5) }, { weight: 1, arbitrary: fc.constantFrom('200', '', null, undefined, -5, 'x', ' 50 ') });
const apparatusFees = fc.oneof(
  { weight: 4, arbitrary: fc.dictionary(fc.constantFrom(...APPARATUS), fc.oneof(fc.constantFrom(0, 50, 100, 120.5), fc.constantFrom('75', null, 'x')), { maxKeys: 3 }) },
  { weight: 1, arbitrary: fc.constantFrom(undefined, null) },
);

const competition = fc.record(
  {
    registrationOpenDate: maybeDay(-20, 0),
    feeDueDate: maybeDay(0, 10),
    endDate: maybeDay(8, 20),
    lateFee: fc.oneof(fc.constantFrom(0, 100, 50.5), fc.constantFrom('100', -10, null, undefined, 'x')),
    playerFee: feeAmount,
    apparatusFees,
  },
  { requiredKeys: [] },
);

/** Instants at and around every window edge, plus ordinary times. */
const at = fc.oneof(
  { weight: 4, arbitrary: fc.tuple(fc.integer({ min: -21, max: 21 }), fc.constantFrom(0, -1, 1, DAY - 1, DAY, 12 * 3600000)).map(([d, ms]) => new Date(BASE + d * DAY + ms)) },
  { weight: 1, arbitrary: fc.integer({ min: BASE - 30 * DAY, max: BASE + 30 * DAY }).map((ms) => new Date(ms)) },
  { weight: 1, arbitrary: fc.constantFrom('2026-12-05', '2026-12-05T23:59:59.999Z', undefined, 'x') },
);

const player = fc.record(
  {
    player: fc.oneof(fc.constantFrom(...PLAYER_IDS.slice(0, 10)), fc.constantFrom(...PLAYER_IDS.slice(0, 10)).map((id) => ({ _id: id })), fc.constantFrom(null, undefined)),
    apparatus: fc.oneof(
      fc.subarray(APPARATUS),
      fc.constantFrom(['Pole Mallakhamb', 'Pole Mallakhamb'], 'Rope Mallakhamb', '', null, undefined),
      fc.dictionary(fc.constantFrom('competition_1', 'competition_2', 'competition_3'), fc.subarray(APPARATUS), { maxKeys: 3 }),
    ),
  },
  { requiredKeys: ['player'] },
);
const players = fc.array(player, { maxLength: 8 });
const paidEntries = fc.array(
  fc.record({ player: fc.oneof(fc.constantFrom(...PLAYER_IDS.slice(0, 10)), fc.constantFrom(...PLAYER_IDS.slice(0, 10)).map((id) => ({ _id: id }))), amount: fc.constantFrom(100, 250, 0), paidAt: fc.constant(new Date(BASE - 5 * DAY)) }, { requiredKeys: ['player'] }),
  { maxLength: 5 },
);
const AGE_GROUPS = ['Under10', 'Under12', 'Under14', 'Under18', 'Above18', 'above 18'];
const team = fc.record(
  {
    paymentStatus: fc.constantFrom('completed', 'pending', 'failed', undefined),
    paidEntries,
    players: fc.array(fc.record({ player: fc.constantFrom(...PLAYER_IDS.slice(0, 10)), ageGroup: fc.constantFrom(...AGE_GROUPS), gender: fc.constantFrom('Male', 'Female', 'male') }), { maxLength: 6 }),
  },
  { requiredKeys: ['players'] },
);
const discount = fc.oneof(
  { weight: 4, arbitrary: fc.record({ enabled: fc.constantFrom(true, false, 'true', undefined), code: fc.constantFrom('E2EFULL', 'e2efull', '', 'ÉTÉ', undefined) }, { requiredKeys: [] }) },
  { weight: 1, arbitrary: fc.constantFrom(null, undefined) },
);
const submittedCode = fc.constantFrom('E2EFULL', 'e2efull', 'E2EFULL ', '', 'ÉTÉ', 'ÉTÉ', null, undefined, 123);

const operations = {
  resolveFeeWindow: { run: (c, t) => fees.resolveFeeWindow(c, t), args: fc.tuple(competition, at) },
  calculatePlayerFee: { run: (p, c) => fees.calculatePlayerFee(p, c), args: fc.tuple(player, competition) },
  calculateTeamPaymentAmount: { run: (ps, c, t, paid) => fees.calculateTeamPaymentAmount(ps, c, t, paid), args: fc.tuple(players, competition, at, paidEntries) },
  paidEntriesAfterPayment: { run: (ps, paid, c, t) => fees.paidEntriesAfterPayment(ps, paid, c, t), args: fc.tuple(players, paidEntries, competition, at) },
  ageGenderBreakdown: { run: (teams) => fees.ageGenderBreakdown(teams), args: fc.tuple(fc.array(team, { maxLength: 4 })) },
  calculatePlayerAdditionAmount: { run: (p, c, t) => fees.calculatePlayerAdditionAmount(p, c, t), args: fc.tuple(player, competition, at) },
  applyDiscountCode: { run: (amount, code, cfg) => fees.applyDiscountCode(amount, code, cfg), args: fc.tuple(fc.oneof(feeAmount, fc.integer({ min: 0, max: 5000 })), submittedCode, discount) },
  assertPaymentWindowOpen: { run: (c, t) => fees.assertPaymentWindowOpen(c, t), args: fc.tuple(competition, at) },
};

function curated() {
  const comp = { registrationOpenDate: '2026-11-20', feeDueDate: '2026-12-05', endDate: '2026-12-13', lateFee: 100, playerFee: 250, apparatusFees: { 'Rope Mallakhamb': 50 } };
  const t = (iso) => new Date(iso);
  return {
    resolveFeeWindow: [
      [comp, t('2026-11-19T23:59:59.999Z')],
      [comp, t('2026-11-20T00:00:00.000Z')],
      [comp, t('2026-12-05T23:59:59.999Z')],
      [comp, t('2026-12-06T00:00:00.000Z')],
      [comp, t('2026-12-13T23:59:59.999Z')],
      [comp, t('2026-12-14T00:00:00.000Z')],
      [{}, undefined],
      [null, undefined],
    ],
    calculateTeamPaymentAmount: [
      [[{ player: 'a', apparatus: ['Rope Mallakhamb'] }, { player: 'b' }], comp, t('2026-12-06T10:00:00Z'), [{ player: 'a', amount: 300 }]],
      [[], comp, t('2026-12-01T00:00:00Z'), []],
      [[{ player: 'a' }], { ...comp, playerFee: null }, t('2026-12-01T00:00:00Z'), []],
    ],
  };
}

const counts = { calculateTeamPaymentAmount: { committed: 1000 }, paidEntriesAfterPayment: { committed: 1000 }, calculatePlayerAdditionAmount: { committed: 1000 } };

module.exports = { name: 'fees', operations, curated, counts };
