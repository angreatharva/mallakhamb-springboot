#!/usr/bin/env node
'use strict';
/**
 * The Razorpay webhook (Stage 4, payment PY2; re-sync f54329c): Node's real server in production (contract/login.js's
 * settings) answering Razorpay at /api/public/payments/razorpay/webhook and /api/webhooks/razorpay, called as Razorpay
 * calls it (no cookies, no CSRF token), signed with the webhook secret: the CSRF exemption, the signature checks,
 * ignored events, the entry found by any order saved on it, submitted and paid once, a late "failed" that changes
 * nothing, money that cannot be used kept for review (a withdrawn team's found by the notes on Razorpay's order, from
 * contract/razorpay-fake.json), and the odd payloads (no amount, a string amount, no payment id,
 * a numeric order id). Two short runs: no webhook secret (the key secret signs), and no secret at all.
 * Output: contract/webhook.json, contract/webhook-keysecret.json, contract/webhook-nosecret.json.
 *
 *   node contract/webhook.js [--check]
 */
const path = require('node:path');
const crypto = require('node:crypto');
const L = require('./login');
const { recordSteps } = require('./browser-steps');
const { startRazorpayFake } = require('./razorpay-fake');

const DIR = path.join(__dirname, '..', '..', '..', 'contract');
const MONGO_PORT = 27195;
const NODE_PORT = 5169;
const FAKE_PORT = 5173;
const DB = 'twin_test_webhook_e2e';
const COMP = '64c000000000000000000009';
const GONE = '64c0000000000000000000ce';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const DAY = 864e5;
const WEBHOOK_SECRET = 'twinrun-only-webhook-secret';
const KEY_SECRET = 'twinrun-only-not-a-secret-rzp';

const P = (n) => `64a00000000000000000001${n}`;
const DESK_ADMIN = '64a0000000000000000000a1';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  const player = (n) => ({ player: L.oid(P(n)), gender: 'Female', ageGroup: 'Under14', apparatus: { competition_1: ['Rope Mallakhamb'] } });
  // one athlete, unpaid: 300 before the due date (yesterday), 350 after it
  const reg = (n, orders, extra = {}) => ({
    team: L.oid(T(n)), coach: L.oid(C(n)), isSubmitted: false, paymentStatus: 'pending', players: [player(n)],
    paymentOrders: orders.map((orderId) => ({ orderId })), ...extra,
  });
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', status: 'upcoming',
      startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), feeDueDate: L.date(L.NOW - DAY),
      playerFee: 300, lateFee: 50, isDeleted: false,
      registeredTeams: [
        { team: L.oid(T(9)), coach: L.oid(C(9)), isSubmitted: false, players: [] },
        // three clicks on Pay; the second order is the one paid
        reg(1, ['order_wh1a', 'order_wh1', 'order_wh1c']),
        // at the walk-in desk
        reg(2, [], { paymentOrders: [{ orderId: 'order_wh2', recordedBy: L.oid(DESK_ADMIN) }] }),
        reg(3, ['order_wh3']), reg(4, ['order_wh4']), reg(5, ['order_wh5']), reg(6, ['12345']),
        reg(7, ['order_dup']),
        // paid, then reopened by the Super Admin with nobody added
        reg(8, ['order_reopened'], { paymentStatus: 'completed', paymentId: 'pay_reopened', paymentOrderId: 'order_reopened', paymentAmount: 300, paidEntries: [{ player: L.oid(P(8)), amount: 300, paidAt: L.date(L.NOW - 5 * DAY) }] }),
        // an entry from before orders were saved: only the paid order's id
        { ...reg(0, []), paymentOrders: undefined, paymentOrderId: 'order_old' },
      ],
      ...base,
    },
    { _id: L.oid(GONE), name: 'Called Off', level: 'state', place: 'Pune', startDate: L.date(L.NOW + 9 * DAY), endDate: L.date(L.NOW + 10 * DAY), playerFee: 300, isDeleted: true, registeredTeams: [reg(8, ['order_gone'])], ...base },
  );
  // a payment already recorded by verify-and-submit
  s.transactions = [{ _id: L.oid('64e000000000000000000001'), source: 'coach', type: 'team_submission', amount: 350, competition: L.oid(COMP), team: L.oid(T(7)), coach: L.oid(C(7)), paymentStatus: 'completed', description: 'Team submitted', metadata: { razorpay_payment_id: 'pay_dup' }, isDeleted: false, ...base }];
  return s;
}

const PUBLIC = '/api/public/payments/razorpay/webhook';
const PRIVATE = '/api/webhooks/razorpay';
const hmac = (secret, text) => crypto.createHmac('sha256', secret).update(text).digest('hex');
const event = (name, entity) => ({ entity: 'event', event: name, contains: ['payment'], payload: { payment: { entity } }, created_at: 1798446600 });
const pay = (order, id, amount, extra = {}) => ({ id, entity: 'payment', amount, currency: 'INR', status: 'captured', order_id: order, method: 'upi', ...extra });
/** A delivery: the body signed with `secret` (or the signature given), sent to `p`. */
const hook = (name, body, { secret = WEBHOOK_SECRET, signature, p = PUBLIC } = {}) => ({
  name, actor: 'razorpay', server: true, method: 'POST', path: p, body,
  sendHeaders: { 'X-Razorpay-Signature': signature !== undefined ? signature : hmac(secret, JSON.stringify(body)) },
});
const unsigned = (name, body) => ({ name, actor: 'razorpay', server: true, method: 'POST', path: PUBLIC, body });

const captured = (order, id = 'pay_wh1', amount = 35000) => event('payment.captured', pay(order, id, amount));
const STEPS = [
  // ---- the CSRF check: past it only at the two exact paths, POST only
  hook('a trailing slash', captured('order_wh1'), { p: `${PRIVATE}/` }),
  hook('another route, signed the same', captured('order_wh1'), { p: '/api/webhooks/other' }),
  { ...hook('PUT', captured('order_wh1')), method: 'PUT' },
  // ---- the signature
  unsigned('no signature', captured('order_wh1')),
  hook('an empty signature', captured('order_wh1'), { signature: '' }),
  hook('signed with the key secret', captured('order_wh1'), { secret: KEY_SECRET }),
  hook('a short signature', captured('order_wh1'), { signature: 'abc123' }),
  hook('upper-case hex', captured('order_wh1'), { signature: hmac(WEBHOOK_SECRET, JSON.stringify(captured('order_wh1'))).toUpperCase() }),
  // ---- nothing to apply
  hook('an event it does not handle', event('order.paid', pay('order_wh1', 'pay_wh1', 35000))),
  hook('no event', { payload: { payment: { entity: pay('order_wh1', 'pay_wh1', 35000) } } }),
  hook('no order id', event('payment.captured', pay(undefined, 'pay_wh1', 35000))),
  hook('a blank order id', captured('')),
  hook('the payload is not an object', { event: 'payment.captured', payload: 'payment' }),
  // not JSON: express.json leaves req.rawBody unset, so the signature is over ''
  { name: 'not JSON, signed over nothing', actor: 'razorpay', server: true, method: 'POST', path: PUBLIC, raw: { type: 'text/plain', base64: Buffer.from('event=payment.captured').toString('base64') }, sendHeaders: { 'X-Razorpay-Signature': hmac(WEBHOOK_SECRET, '') } },
  { name: 'not JSON, signed over the text', actor: 'razorpay', server: true, method: 'POST', path: PUBLIC, raw: { type: 'text/plain', base64: Buffer.from('event=payment.captured').toString('base64') }, sendHeaders: { 'X-Razorpay-Signature': hmac(WEBHOOK_SECRET, 'event=payment.captured') } },
  hook('an order nobody has', captured('order_nope')),
  hook('an order on a deleted meet', captured('order_gone')),
  hook('an entry holding only paymentOrderId', captured('order_old', 'pay_old')),
  hook('an order of another system', captured('order_foreign', 'pay_foreign')),
  hook('an order whose notes name no team', captured('order_noteam', 'pay_noteam')),
  hook('an order whose notes are not ids', captured('order_badnotes', 'pay_badnotes')),
  hook('an order Razorpay does not know', captured('order_unknown', 'pay_unknown')),
  hook('a withdrawn team, failed', event('payment.failed', pay('order_withdrawn', 'pay_withdrawn', 35000, { status: 'failed' }))),
  hook('a withdrawn team, captured', captured('order_withdrawn', 'pay_withdrawn')),
  hook('a withdrawn team, delivered again', captured('order_withdrawn', 'pay_withdrawn')),
  hook('a withdrawn team, paid at the desk', captured('order_withdrawn_desk', 'pay_withdrawn_desk')),
  // ---- applied
  hook('failed, before any payment', event('payment.failed', pay('order_wh1a', 'pay_wh1a', 35000, { status: 'failed', error_code: 'BAD_REQUEST_ERROR' })), { p: PRIVATE }),
  hook('captured: submitted and paid', captured('order_wh1')),
  hook('captured, delivered again', captured('order_wh1')),
  hook('failed, after the entry is paid', event('payment.failed', pay('order_wh1a', 'pay_wh1b', 35000, { status: 'failed' }))),
  hook('captured: a second payment', captured('order_wh1c', 'pay_wh1c')),
  hook('captured: a second payment, delivered again', captured('order_wh1c', 'pay_wh1c')),
  hook('captured at the desk, paid before the due date', event('payment.captured', pay('order_wh2', 'pay_wh2', 30000, { created_at: Math.floor((L.NOW - 2 * DAY) / 1000) }))),
  hook('failed, then the same payment captured (1)', event('payment.failed', pay('order_wh3', 'pay_wh3', 35000, { status: 'failed' }))),
  hook('failed, then the same payment captured (2)', captured('order_wh3', 'pay_wh3')),
  hook('failed again after that capture', event('payment.failed', pay('order_wh3', 'pay_wh3', 35000, { status: 'failed' }))),
  hook('captured: the wrong amount', captured('order_wh4', 'pay_wh4', 30000)),
  hook('captured: padded payment id, amount a string', event('payment.captured', pay('order_wh4', '  pay_wh4b ', '35000'))),
  hook('captured: amount null, payment id a number', event('payment.captured', pay('order_wh4', 777, null))),
  hook('captured: amount not a number', event('payment.captured', pay('order_wh4', 'pay_wh4c', 'lots'))),
  hook('captured: no payment id, no amount', event('payment.captured', { entity: 'payment', order_id: 'order_wh5' })),
  hook('captured: a padded payment id, the right amount', captured('order_wh5', '  pay_wh5 ')),
  hook('captured: a numeric order id', event('payment.captured', pay(12345, 'pay_wh6', 35000))),
  hook('captured: the payment recorded already', captured('order_dup', 'pay_dup')),
  hook('captured again after the team was reopened', captured('order_reopened', 'pay_reopened')),
  hook('captured: a new payment for a reopened team that owes nothing', captured('order_reopened', 'pay_reopened2')),
  hook('captured: padded order id', captured(' order_wh1 ', 'pay_wh1d')),
];

const KEY_STEPS = [
  hook('no webhook secret: the key secret signs', event('order.paid', {}), { secret: KEY_SECRET }),
  hook('no webhook secret: signed with another', event('order.paid', {})),
];
const NONE_STEPS = [hook('no secret at all', event('order.paid', {}))];

(async () => {
  const run = (label, steps, nodeEnv, collections) => recordSteps({
    label,
    script: 'webhook.js',
    out: path.join(DIR, `${label}.json`),
    mongoPort: MONGO_PORT,
    nodePort: NODE_PORT,
    db: DB,
    collections,
    nodeEnv,
    seed: seed(),
    steps,
    settle: () => 0,
    recordIndexes: collections.length > 0,
  });
  const fake = await startRazorpayFake({ port: FAKE_PORT, mongoUri: `mongodb://127.0.0.1:${MONGO_PORT}/${DB}` });
  try {
    await run('webhook', STEPS, {
      RAZORPAY_WEBHOOK_SECRET: WEBHOOK_SECRET, RAZORPAY_KEY_ID: 'rzp_test_twinrun', RAZORPAY_KEY_SECRET: KEY_SECRET,
      TWINRUN_RAZORPAY_HOST: `http://127.0.0.1:${FAKE_PORT}`,
    }, ['competitions', 'transactions']);
  } finally {
    await fake.stop();
  }
  await run('webhook-keysecret', KEY_STEPS, { RAZORPAY_KEY_SECRET: KEY_SECRET }, []);
  await run('webhook-nosecret', NONE_STEPS, {}, []);
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
