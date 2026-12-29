#!/usr/bin/env node
'use strict';
/**
 * The coach paying for their own team (Stage 4, payment PY1): Node's real server in production (contract/login.js's
 * settings, test Razorpay keys, the twin's discount code TWINRUNFREE) answering coaches at /api/coaches/payments/
 * {create-order,verify-and-submit,resubmit,discount/validate,discount/redeem}, with the SDK pointed at the local fake
 * (contract/razorpay-fake.js on contract/razorpay-fake.json). Walk-in W5b/W5c hold the service's every branch; this
 * holds the routes: role, meet context and lock, the code's checks, a co-coach acting as the main coach, each write.
 * Output: contract/coachpay.json.
 *
 *   node contract/coachpay.js [--check]
 */
const path = require('node:path');
const L = require('./login');
const crypto = require('node:crypto');
const { recordSteps } = require('./browser-steps');
const { startRazorpayFake } = require('./razorpay-fake');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'coachpay.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const COMP_C = '64c0000000000000000000cc';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const Q = (n) => `64a00000000000000000002${n}`;
const DAY = 864e5;

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.admins[0].competitions.push(L.oid(COMP_C));
  const coach = (n, first) => ({ _id: L.oid(C(n)), firstName: first, lastName: 'Coach', email: `c${n}@x.test`, phone: `900000000${n}`, password: L.hash('Coach-Pass-1'), isActive: true, ...base });
  s.coaches.push(coach(2, 'Dee'), coach(3, 'Cyra'), coach(4, 'Noteam'), coach(5, 'Fresh'), coach(6, 'Owes'), coach(7, 'Empty'), coach(8, 'Helper'));
  s.teams = [1, 2, 3, 5, 6, 7].map((n) => ({ _id: L.oid(T(n)), name: ['', 'Tigers', 'Lions', 'Hawks', '', 'Eagles', 'Owls', 'Crows'][n], coach: L.oid(C(n)), isActive: true, coCoaches: n === 2 ? [L.oid(C(8))] : [], ...base }));
  const kid = (n, firstName, lastName, gender, dob, extra = {}) => ({
    _id: L.oid(P(n)), firstName, lastName, gender, dateOfBirth: L.date(Date.parse(`${dob}T00:00:00Z`)), loginId: `${firstName.toLowerCase().replace(/[^a-z]/g, '')}.${n}`, isActive: true, levelTeams: [], ...base, ...extra,
  });
  s.players.push(
    kid(1, 'Asha', 'Rao', 'Female', '2014-02-03', { team: L.oid(T(1)) }),
    kid(2, 'Ravi', 'Kale', 'Male', '2015-05-05', { team: L.oid(T(2)), levelTeams: [{ level: 'district', team: L.oid(T(2)) }] }),
    kid(3, 'Meera', 'Joshi', 'Female', '2013-07-07'),
    kid(4, 'Om', 'Patil', 'Male', '2016-01-01', { team: L.oid(T(3)) }),
    kid(5, 'Sai', 'Dev', 'Male', '2014-09-09', { team: L.oid(T(1)) }),
    kid(6, 'Neha', 'Shah', 'Female', '2014-01-01'),
    kid(7, 'Ria', 'D&#x27;Souza', 'Female', '2012-03-03'),
    kid(8, 'Kai', 'Lee', 'Male', '2014-04-04', { team: L.oid(T(2)) }),
    kid(9, 'Tara', 'Nair', 'Female', '2014-06-07', { team: L.oid(T(1)) }),
  );
  const more = (n, firstName, lastName, gender, dob, extra = {}) => ({ ...kid(0, firstName, lastName, gender, dob, extra), _id: L.oid(Q(n)), loginId: `${firstName.toLowerCase()}.q${n}` });
  s.players.push(
    // this team's at this level only, through levelTeams: links itself
    more(0, 'Zoe', 'Kim', 'Female', '2013-05-05', { team: L.oid(T(5)), levelTeams: [{ level: 'district', team: L.oid(T(1)) }] }),
    // on this team, but another team holds them here: never automatic
    more(1, 'Leo', 'Das', 'Male', '2014-03-03', { team: L.oid(T(1)), levelTeams: [{ level: 'district', team: L.oid(T(2)) }] }),
    // another team's, entered by it in this meet
    more(2, 'Max', 'Roy', 'Male', '2015-02-02', { team: L.oid(T(3)) }),
    // close to Neha Shah by name on the same day
    more(3, 'Nina', 'Shah', 'Female', '2014-01-01'),
    ...[2, 3, 4, 5, 6].map((d, i) => more(4 + i, 'Neha', 'Shah', 'Female', `2014-01-0${d}`)),
  );
  const entry = (id, gender, ageGroup, apparatus) => ({ player: L.oid(id), gender, ageGroup, apparatus });
  const paid = (id, amount) => ({ player: L.oid(id), amount, paidAt: L.date(L.NOW - 5 * DAY) });
  const meet = (id) => s.competitions.find((c) => c._id.$oid === id);
  meet(COMP_B).registeredTeams = [];
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', status: 'upcoming',
      startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), feeDueDate: L.date(L.NOW - DAY),
      playerFee: 300, lateFee: 50, apparatusFees: { 'Hanging Mallakhamb': 25 }, maxTeamSize: 4, isDeleted: false,
      competitionTypes: ['competition_1', 'competition_2'],
      apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb', 'Hanging Mallakhamb'], Female: ['Rope Mallakhamb'] }, competition_2: { Male: ['Rope Mallakhamb'] } },
      ageGroups: [
        { gender: 'Male', ageGroup: 'Under10' }, { gender: 'Male', ageGroup: 'Under12' }, { gender: 'Male', ageGroup: 'Under14' },
        { gender: 'Male', ageGroup: 'CustomOpen' },
        { gender: 'Female', ageGroup: 'Under12' }, { gender: 'Female', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under16' },
        { gender: 'Female', ageGroup: 'CustomMini' },
      ],
      customAgeGroups: [{ key: 'CustomOpen', label: 'Open', minAge: 15, maxAge: null }, { key: 'CustomMini', label: 'Mini', minAge: 5, maxAge: 7 }],
      registeredTeams: [
        { team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: false, players: [entry(P(1), 'Female', 'Under14', ['Rope Mallakhamb'])] },
        // submitted at the desk, nothing paid yet
        { team: L.oid(T(2)), coach: L.oid(C(2)), isSubmitted: false, paymentStatus: 'pending', players: [entry(P(4), 'Male', 'Under10', ['Pole Mallakhamb']), entry(P(8), 'Male', 'Under14', ['Pole Mallakhamb', 'Hanging Mallakhamb'])] },
        // paid from the dashboard
        { team: L.oid(T(3)), coach: L.oid(C(3)), isSubmitted: true, paymentStatus: 'completed', paymentAmount: 35000, paymentId: 'pay_3', players: [entry(Q(2), 'Male', 'Under12', ['Pole Mallakhamb'])], paidEntries: [paid(Q(2), 350)] },
        // reopened, everyone still on it paid for
        { team: L.oid(T(5)), coach: L.oid(C(5)), isSubmitted: false, paymentStatus: 'completed', paymentAmount: 35000, players: [entry(Q(0), 'Female', 'Under14', ['Rope Mallakhamb'])], paidEntries: [paid(Q(0), 350), paid(Q(1), 350)] },
        // reopened, and one player added since
        { team: L.oid(T(6)), coach: L.oid(C(6)), isSubmitted: false, paymentStatus: 'completed', players: [entry(P(5), 'Male', 'Under14', ['Pole Mallakhamb']), entry(P(9), 'Female', 'Under14', ['Rope Mallakhamb'])], paidEntries: [paid(P(5), 300)] },
        // reopened, and every player taken off
        { team: L.oid(T(7)), coach: L.oid(C(7)), isSubmitted: false, paymentStatus: 'completed', players: [], paidEntries: [paid(P(6), 300)] },
        // a team since deleted
        { team: L.oid(T(4)), coach: L.oid(C(4)), isSubmitted: false, players: [entry(P(3), 'Female', 'Under14', ['Rope Mallakhamb'])] },
      ],
    },
    { _id: L.oid(COMP_C), name: 'Last Week', level: 'state', place: 'Pune', startDate: L.date(L.NOW - 8 * DAY), endDate: L.date(L.NOW - 7 * DAY), playerFee: 300, isDeleted: false, registeredTeams: [{ team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: false, players: [entry(P(1), 'Female', 'Under14', ['Rope Mallakhamb'])] }], ...base },
  );
  // the webhook recorded this payment already
  s.transactions = [{ _id: L.oid('64e000000000000000000001'), source: 'coach', type: 'team_submission', amount: 725, competition: L.oid(COMP), team: L.oid(T(1)), coach: L.oid(C(1)), paymentStatus: 'completed', description: 'Recorded by the webhook', metadata: { razorpay_payment_id: 'pay_used' }, isDeleted: false, ...base }];
  return s;
}

const co = (actor) => (name, method, p, body) => ({ name, actor, method, path: p, userType: 'coach', ...(body !== undefined ? { body } : {}) });
const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const at = (what, meet = COMP) => `/api/coaches/payments/${what}?competitionId=${meet}`;
const [cy, dee, cyra, noteam, fresh, owes, empty, helper] = ['cy', 'dee', 'cyra', 'noteam', 'fresh', 'owes', 'empty', 'helper'].map(co);
const KEY_ID = 'rzp_test_twinrun';
const KEY_SECRET = 'twinrun-only-not-a-secret-rzp';
const FAKE_PORT = 5168;
const CODE = 'TWINRUNFREE';
const sign = (order, payment) => crypto.createHmac('sha256', KEY_SECRET).update(`${order}|${payment}`).digest('hex');
const paid = (order, payment, signature = sign(order, payment)) => ({ razorpay_order_id: order, razorpay_payment_id: payment, razorpay_signature: signature });

const STEPS = [
  signIn('cy', L.P.coach, 'coach@x.test', 'Coach-Pass-1'),
  ...[[2, 'dee'], [3, 'cyra'], [4, 'noteam'], [5, 'fresh'], [6, 'owes'], [7, 'empty'], [8, 'helper']].map(([n, a]) => signIn(a, L.P.coach, `c${n}@x.test`, 'Coach-Pass-1')),
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  // ---- the guards: a coach, a meet, a meet still open
  { name: 'order: an admin', actor: 'ada', method: 'POST', path: at('create-order'), userType: 'admin', body: {} },
  dee('order: no meet', 'POST', '/api/coaches/payments/create-order', {}),
  cy('order: the meet has ended (locked)', 'POST', at('create-order', COMP_C), {}),
  cy('validate: the meet has ended (locked)', 'POST', at('discount/validate', COMP_C), { discountCode: CODE }),
  // ---- the order
  noteam('order: team gone', 'POST', at('create-order'), {}),
  fresh('order: everyone paid already', 'POST', at('create-order'), {}),
  owes('order: Razorpay refuses it', 'POST', at('create-order'), {}),
  cyra('order: a team not in this meet', 'POST', at('create-order', COMP_B), {}),
  dee('order: created', 'POST', at('create-order'), {}),
  // ---- the checkout's answer
  dee('verify: nothing sent', 'POST', at('verify-and-submit'), {}),
  dee('verify: blank ids', 'POST', at('verify-and-submit'), { razorpay_order_id: ' ', razorpay_payment_id: '', razorpay_signature: 'x' }),
  dee('verify: wrong signature', 'POST', at('verify-and-submit'), paid('order_ok', 'pay_ok', sign('order_ok', 'pay_other'))),
  dee('verify: an order for someone else', 'POST', at('verify-and-submit'), paid('order_for_other', 'pay_other')),
  helper('verify: the co-coach pays for the main coach', 'POST', at('verify-and-submit'), { ...paid('order_ok', 'pay_ok'), extra: 'kept' }),
  dee('verify: again, already submitted', 'POST', at('verify-and-submit'), paid('order_any', 'pay_any', 'not-checked')),
  // ---- resubmitting a reopened team
  cy('resubmit: never paid', 'POST', at('resubmit'), {}),
  owes('resubmit: a player added since', 'POST', at('resubmit'), {}),
  empty('resubmit: no players left', 'POST', at('resubmit'), {}),
  fresh('resubmit: everyone paid, locked again', 'POST', at('resubmit'), {}),
  cyra('resubmit: already submitted', 'POST', at('resubmit'), {}),
  // ---- the discount code: the checks
  cy('validate: no code', 'POST', at('discount/validate'), {}),
  cy('validate: null code', 'POST', at('discount/validate'), { discountCode: null }),
  cy('validate: a number', 'POST', at('discount/validate'), { discountCode: 12345 }),
  cy('validate: a list', 'POST', at('discount/validate'), { discountCode: [CODE] }),
  cy('validate: blank code', 'POST', at('discount/validate'), { discountCode: '   ' }),
  cy('validate: code too long', 'POST', at('discount/validate'), { discountCode: 'x'.repeat(129) }),
  cy('validate: 128 characters, wrong', 'POST', at('discount/validate'), { discountCode: 'x'.repeat(128) }),
  cy('redeem: no code', 'POST', at('discount/redeem'), {}),
  // ---- the discount code: quote and redeem
  cy('validate: wrong code', 'POST', at('discount/validate'), { discountCode: 'NOPE' }),
  cy('validate: right code, padded', 'POST', at('discount/validate'), { discountCode: `  ${CODE}  ` }),
  cyra('validate: already submitted', 'POST', at('discount/validate'), { discountCode: CODE }),
  owes('validate: right code', 'POST', at('discount/validate'), { discountCode: CODE }),
  noteam('redeem: team gone', 'POST', at('discount/redeem'), { discountCode: CODE }),
  cy('redeem: wrong code', 'POST', at('discount/redeem'), { discountCode: 'twinrunfree' }),
  cy('redeem: right code, padded, submitted', 'POST', at('discount/redeem'), { discountCode: ` ${CODE} ` }),
  cy('redeem: again, already submitted', 'POST', at('discount/redeem'), { discountCode: 'ANYTHING' }),
  helper('redeem: the co-coach, already submitted', 'POST', at('discount/redeem'), { discountCode: CODE }),
  // ---- money the bank only holds
  owes('verify: authorized, and Razorpay will not capture it', 'POST', at('verify-and-submit'), paid('order_held', 'pay_held')),
  owes('verify: authorized, captured by Razorpay first', 'POST', at('verify-and-submit'), paid('order_held', 'pay_held_first')),
];

(async () => {
  const fake = await startRazorpayFake({ port: FAKE_PORT, mongoUri: 'mongodb://127.0.0.1:27194/twin_test_coachpay_e2e' });
  try {
    await recordSteps({
      label: 'coachpay',
      script: 'coachpay.js',
      out: OUT,
      mongoPort: 27194,
      nodePort: 5167,
      db: 'twin_test_coachpay_e2e',
      collections: ['competitions', 'auditlogs', 'transactions', 'e2e_razorpay'],
      nodeEnv: {
        RAZORPAY_KEY_ID: KEY_ID,
        RAZORPAY_KEY_SECRET: KEY_SECRET,
        TWINRUN_RAZORPAY_HOST: `http://127.0.0.1:${FAKE_PORT}`,
      },
      seed: seed(),
      steps: STEPS,
      settle: () => 0,
      recordIndexes: true,
    });
  } finally {
    await fake.stop();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
