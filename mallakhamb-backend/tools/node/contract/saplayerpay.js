#!/usr/bin/env node
'use strict';
/**
 * The Super Admin adding an athlete to an entry (Stage 4, payment PY4): Node's real server in production
 * (contract/login.js's settings, test Razorpay keys) answering POST /api/superadmin/players/add, and the paid way,
 * /api/superadmin/players/payment/{create,verify}, with the SDK pointed at the local fake (contract/razorpay-fake.js
 * on contract/razorpay-fake.json), and Razorpay's webhook for these orders. Every refusal before money moves, the form
 * saved with the order, every check of the checkout's answer, and the writes: the player, the squad and paid entry, the
 * transaction, whether the browser or the webhook comes first, and money that cannot be used kept for review.
 * Output: contract/saplayerpay.json.
 *
 *   node contract/saplayerpay.js [--check]
 */
const path = require('node:path');
const crypto = require('node:crypto');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { startRazorpayFake } = require('./razorpay-fake');

const OUT = path.join(__dirname, '..', '..', '..', 'contract', 'saplayerpay.json');
const COMP = '64c000000000000000000009';
const COMP_B = '64c0000000000000000000cb';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const P = (n) => `64a00000000000000000001${n}`;
const DAY = 864e5;
const KEY_ID = 'rzp_test_twinrun';
const KEY_SECRET = 'twinrun-only-not-a-secret-rzp';
const FAKE_PORT = 5172;
const WEBHOOK_SECRET = 'twinrun-only-webhook-secret';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  s.coaches.push({ _id: L.oid(C(2)), firstName: 'Dee', lastName: 'Coach', email: 'c2@x.test', phone: '9000000002', password: L.hash('Coach-Pass-1'), isActive: true, ...base });
  // Owls: the fake refuses orders for this team name
  s.teams = [[1, 'Tigers'], [2, 'Owls'], [3, 'Gone']].map(([n, name]) => ({ _id: L.oid(T(n)), name, coach: L.oid(C(n === 3 ? 1 : n)), isActive: true, coCoaches: [], ...base }));
  s.teams = s.teams.filter((t) => t._id.$oid !== T(3)); // entered, then deleted
  const kid = (n, firstName, gender, dob, extra = {}) => ({
    _id: L.oid(P(n)), firstName, lastName: 'Rao', gender, dateOfBirth: L.date(Date.parse(`${dob}T00:00:00Z`)), loginId: `${firstName.toLowerCase()}.${n}`, emailType: 'self', email: `${firstName.toLowerCase()}@kid.in`, isActive: true, levelTeams: [], ...base, ...extra,
  });
  s.players.push(kid(1, 'Asha', 'Female', '2013-02-03'), kid(2, 'Mira', 'Female', '2013-04-04'), kid(3, 'Ravi', 'Male', '2013-05-05'), kid(4, 'Gia', 'Female', '2013-03-03'), kid(5, 'Uma', 'Female', '2013-07-07'));
  const entry = (id, gender, ageGroup) => ({ player: L.oid(id), gender, ageGroup, apparatus: { competition_1: gender === 'Male' ? ['Pole Mallakhamb'] : ['Rope Mallakhamb'] } });
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', status: 'upcoming',
      startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), feeDueDate: L.date(L.NOW - DAY),
      playerFee: 300, lateFee: 50, apparatusFees: { 'Hanging Mallakhamb': 25 }, maxTeamSize: 6, isDeleted: false,
      competitionTypes: ['competition_1', 'competition_2'],
      apparatusByGender: { competition_1: { Male: ['Pole Mallakhamb', 'Hanging Mallakhamb'], Female: ['Rope Mallakhamb'] } },
      ageGroups: [{ gender: 'Male', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under14' }, { gender: 'Female', ageGroup: 'Under12' }],
      registeredTeams: [
        { team: L.oid(T(1)), coach: L.oid(C(1)), isSubmitted: true, paymentStatus: 'completed', players: [entry(P(1), 'Female', 'Under14'), entry(P(2), 'Female', 'Under14'), entry(P(4), 'Female', 'Under14'), entry(P(5), 'Female', 'Under14'), ...[6, 7].map((n) => entry(P(n), 'Female', 'Under14')), entry(P(3), 'Male', 'Under14')], paidEntries: [{ player: L.oid(P(1)), amount: 300, paidAt: L.date(L.NOW - 5 * DAY) }] },
        { team: L.oid(T(2)), coach: L.oid(C(2)), isSubmitted: false, players: [] },
        { team: L.oid(T(3)), coach: L.oid(C(1)), isSubmitted: false, players: [] },
      ],
      ...base,
    },
  );
  // a payment already recorded
  s.transactions = [{ _id: L.oid('64e000000000000000000001'), source: 'coach', type: 'team_submission', amount: 725, competition: L.oid(COMP), team: L.oid(T(1)), coach: L.oid(C(1)), paymentStatus: 'completed', metadata: { razorpay_payment_id: 'pay_used' }, ...base }];
  // a form saved under a key since changed
  s.playerpaymentorders = [{ _id: L.oid('64f500000000000000000001'), orderId: 'order_junk', superAdmin: L.oid('64a0000000000000000000a2'), competition: L.oid(COMP), team: L.oid(T(2)), details: 'v1:AAAA:BBBB:CCCC', createdAt: L.date(L.NOW - DAY), __v: 0 }];
  return s;
}

const signIn = (actor, p, email, password) => ({ name: `${actor}: signs in`, actor, method: 'POST', path: p, body: { email, password } });
const sa = (name, p, body, actor = 'sam', userType = 'superadmin') => ({ name, actor, method: 'POST', path: `/api/superadmin/players/${p}`, userType, body });
const kid = (extra = {}) => ({ competitionId: COMP, teamId: T(1), firstName: 'Neel', lastName: 'Shah', gender: 'Male', ageGroup: 'Under14', dateOfBirth: '2013-06-06', emailType: 'self', email: ' Neel@Kid.IN ', password: 'Kid-Pass-1', apparatus: { competition_1: ['Pole Mallakhamb', 'Hanging Mallakhamb'], competition_2: ['Rope Mallakhamb'] }, ...extra });
const sign = (order, payment) => crypto.createHmac('sha256', KEY_SECRET).update(`${order}|${payment}`).digest('hex');
const paid = (order, payment, signature = sign(order, payment)) => ({ razorpay_order_id: order, razorpay_payment_id: payment, razorpay_signature: signature });

const hook = (name, event, order, id, amount = 37500) => {
  const body = { entity: 'event', event, payload: { payment: { entity: { id, entity: 'payment', amount, currency: 'INR', status: event === 'payment.captured' ? 'captured' : 'failed', order_id: order, method: 'upi', created_at: 1798446600 } } } };
  return { name, actor: 'razorpay', server: true, method: 'POST', path: '/api/webhooks/razorpay', body, sendHeaders: { 'X-Razorpay-Signature': crypto.createHmac('sha256', WEBHOOK_SECRET).update(JSON.stringify(body)).digest('hex') } };
};

const STEPS = [
  signIn('sam', L.P.superadmin, 'super@x.test', 'Super-Pass-1'),
  signIn('ada', L.P.admin, 'admin@x.test', 'Admin-Pass-1'),
  // ---- adding directly
  sa('add: an admin', 'add', kid(), 'ada', 'admin'),
  sa('add: nothing sent', 'add', {}),
  sa('add: unknown meet', 'add', kid({ competitionId: '64c0000000000000000000ee' })),
  sa('add: team not in the meet', 'add', kid({ teamId: T(9) })),
  sa('add: age group not offered', 'add', kid({ ageGroup: 'Under10' })),
  sa('add: age group offered only for the other gender', 'add', kid({ ageGroup: 'Under12' })),
  sa('add: the category is full', 'add', kid({ gender: 'Female', ageGroup: 'Under14' })),
  sa('add: too old for the group', 'add', kid({ dateOfBirth: '2005-01-01' })),
  sa('add: bad email type', 'add', kid({ emailType: 'work' })),
  sa('add: own address missing', 'add', kid({ email: '  ' })),
  sa('add: guardian missing', 'add', kid({ emailType: 'guardian', email: 'mum@x.in', guardian: { name: 'Mum' } })),
  sa('add: address taken', 'add', kid({ email: 'ASHA@kid.in' })),
  sa('add: no email type means the own address', 'add', kid({ emailType: undefined, email: 'ASHA@kid.in' })),
  sa('add: own address', 'add', kid()),
  sa('add: no address, the team\'s coach told', 'add', kid({ firstName: 'Tia', dateOfBirth: '2012-06-06', emailType: 'none', email: undefined, guardian: { name: 'Dad', phone: '9999999999' }, apparatus: undefined })),
  sa('add: a team since deleted, no coach to name', 'add', kid({ teamId: T(3), firstName: 'Zoe', email: 'zoe@kid.in' })),
  // ---- the order
  sa('order: an admin', 'payment/create', kid(), 'ada', 'admin'),
  sa('order: unknown meet', 'payment/create', kid({ competitionId: '64c0000000000000000000ee' })),
  sa('order: team not in the meet', 'payment/create', kid({ teamId: T(9) })),
  sa('order: team since deleted', 'payment/create', kid({ teamId: T(3) })),
  sa('order: the category is full', 'payment/create', kid({ gender: 'Female' })),
  sa('order: too old', 'payment/create', kid({ teamId: T(2), dateOfBirth: '2005-01-01' })),
  sa('order: a guardian missing', 'payment/create', kid({ emailType: 'guardian', email: 'mum@x.in' })),
  sa('order: address taken', 'payment/create', kid({ email: 'ASHA@kid.in' })),
  sa('order: names and team only, as the page once sent', 'payment/create', { competitionId: COMP, teamId: T(1), firstName: 'Neel', lastName: 'Shah' }),
  sa('order: the player model refuses it', 'payment/create', kid({ firstName: ' ', email: 'blank@kid.in', password: '123' })),
  sa('order: Razorpay refuses it', 'payment/create', kid({ teamId: T(2), email: 'owl@kid.in' })),
  sa('order: created', 'payment/create', kid({ firstName: 'Kai', email: 'kai@kid.in' })),
  sa('order: a second', 'payment/create', kid({ firstName: 'Noa', email: 'noa@kid.in' })),
  sa('order: a third', 'payment/create', kid({ firstName: 'Ira', email: 'ira@kid.in' })),
  // ---- the checkout's answer
  sa('verify: an admin', 'payment/verify', { playerData: kid(), payment: paid('order_sa', 'pay_sa') }, 'ada', 'admin'),
  sa('verify: nothing sent', 'payment/verify', {}),
  sa('verify: blank id', 'payment/verify', { playerData: kid(), payment: { ...paid('order_sa', 'pay_sa'), razorpay_payment_id: '' } }),
  sa('verify: wrong signature', 'payment/verify', { playerData: kid(), payment: paid('order_sa', 'pay_sa', sign('order_sa', 'pay_x')) }),
  sa('verify: declined', 'payment/verify', { playerData: kid(), payment: paid('order_ok', 'pay_failed') }),
  sa('verify: another order\'s payment', 'payment/verify', { playerData: kid(), payment: paid('order_ok', 'pay_mismatch') }),
  sa('verify: an order for another meet', 'payment/verify', { playerData: kid(), payment: paid('order_sa_elsewhere', 'pay_sa_elsewhere') }),
  sa('verify: payment already used', 'payment/verify', { playerData: kid(), payment: paid('order_used', 'pay_used') }),
  sa('verify: amount differs', 'payment/verify', { playerData: kid({ teamId: T(2) }), payment: paid('order_ok', 'pay_ok') }),
  sa('verify: paid, added', 'payment/verify', { playerData: kid({ firstName: 'Kai', email: 'kai@kid.in' }), payment: paid('order_sa', 'pay_sa') }),
  sa('verify: the same payment again', 'payment/verify', { playerData: kid({ firstName: 'Lia', email: 'lia@kid.in' }), payment: paid('order_sa', 'pay_sa') }),
  // ---- the webhook, for an order whose form was saved
  hook('webhook: failed', 'payment.failed', 'order_fake_2', 'pay_x'),
  hook('webhook: an order nobody has', 'payment.captured', 'order_nope', 'pay_x'),
  hook('webhook: a form that cannot be read', 'payment.captured', 'order_junk', 'pay_junk'),
  hook('webhook: the browser never came back, added', 'payment.captured', 'order_fake_2', 'pay_fake_2'),
  hook('webhook: delivered again', 'payment.captured', 'order_fake_2', 'pay_fake_2'),
  sa('verify: the webhook was first', 'payment/verify', { playerData: kid({ firstName: 'Noa', email: 'noa@kid.in' }), payment: paid('order_fake_2', 'pay_fake_2') }),
  hook('webhook: the wrong amount', 'payment.captured', 'order_fake_3', 'pay_short_sa', 30000),
  sa('verify: the form saved with the order wins', 'payment/verify', { playerData: kid({ firstName: 'Other', email: 'other@kid.in' }), payment: paid('order_fake_3', 'pay_fake_3') }),
  hook('webhook: the browser was first', 'payment.captured', 'order_fake_3', 'pay_fake_3'),
  hook('webhook: the address was taken meanwhile', 'payment.captured', 'order_fake_1', 'pay_fake_1'),
  hook('webhook: taken, delivered again', 'payment.captured', 'order_fake_1', 'pay_fake_1'),
];

(async () => {
  const fake = await startRazorpayFake({ port: FAKE_PORT, mongoUri: 'mongodb://127.0.0.1:27199/twin_test_saplayerpay_e2e' });
  try {
    await recordSteps({
      label: 'saplayerpay',
      script: 'saplayerpay.js',
      out: OUT,
      mongoPort: 27199,
      nodePort: 5171,
      db: 'twin_test_saplayerpay_e2e',
      collections: ['competitions', 'players', 'transactions', 'playerpaymentorders', 'e2e_razorpay', 'e2e_outbox', 'emailsendlogs'],
      unorderedDocs: ['emailsendlogs'],
      nodeEnv: {
        EMAIL_CAPTURE: 'true',
        RAZORPAY_KEY_ID: KEY_ID,
        RAZORPAY_KEY_SECRET: KEY_SECRET,
        RAZORPAY_WEBHOOK_SECRET: WEBHOOK_SECRET,
        TWINRUN_RAZORPAY_HOST: `http://127.0.0.1:${FAKE_PORT}`,
      },
      seed: seed(),
      steps: STEPS,
      // the Player ID mail goes out after the answer
      settle: (s) => (/players\/add$|payment\/verify$|webhooks\/razorpay$/.test(s.path) ? 300 : 0),
      recordIndexes: true,
    });
  } finally {
    await fake.stop();
  }
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
