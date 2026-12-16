#!/usr/bin/env node
'use strict';
/**
 * The Razorpay webhook (Stage 4, payment PY2): Node's real server in production (contract/login.js's settings)
 * answering Razorpay at /api/public/payments/razorpay/webhook and /api/webhooks/razorpay, signed with the webhook
 * secret: the signature checks, ignored events, the registration found by order id (not on a deleted meet), the
 * transaction recorded once, and the odd payloads (no amount, a string amount, a padded or missing payment id, a
 * numeric order id). Two short runs: no webhook secret (the key secret signs), and no secret at all.
 * Output: contract/webhook.json, contract/webhook-keysecret.json, contract/webhook-nosecret.json.
 *
 *   node contract/webhook.js [--check]
 */
const path = require('node:path');
const crypto = require('node:crypto');
const L = require('./login');
const { recordSteps } = require('./browser-steps');

const DIR = path.join(__dirname, '..', '..', '..', 'contract');
const MONGO_PORT = 27195;
const NODE_PORT = 5169;
const DB = 'twin_test_webhook_e2e';
const COMP = '64c000000000000000000009';
const GONE = '64c0000000000000000000ce';
const C = (n) => `64a0000000000000000000c${n}`;
const T = (n) => `64f0000000000000000000f${n}`;
const DAY = 864e5;
const WEBHOOK_SECRET = 'twinrun-only-webhook-secret';
const KEY_SECRET = 'twinrun-only-not-a-secret-rzp';

function seed() {
  const s = L.accounts();
  const base = { createdAt: L.date(L.NOW - DAY), updatedAt: L.date(L.NOW - DAY), __v: 0 };
  const reg = (n, order, extra = {}) => ({ team: L.oid(T(n)), coach: L.oid(C(n)), isSubmitted: true, paymentStatus: 'pending', paymentOrderId: order, players: [], ...extra });
  s.competitions.push(
    {
      _id: L.oid(COMP), name: 'District Day', level: 'district', place: 'Nashik', status: 'upcoming',
      startDate: L.date(L.NOW + 3 * DAY), endDate: L.date(L.NOW + 4 * DAY), playerFee: 300, isDeleted: false,
      registeredTeams: [
        { team: L.oid(T(9)), coach: L.oid(C(9)), isSubmitted: false, players: [] },
        reg(1, 'order_wh1'), reg(2, 'order_wh2'), reg(3, 'order_wh3'), reg(4, 'order_wh4'), reg(5, 'order_wh5'), reg(6, '12345'),
        reg(7, 'order_dup'),
        // an order id never set to anything: a blank id in a webhook must not find it
        reg(0, ''),
      ],
      ...base,
    },
    { _id: L.oid(GONE), name: 'Called Off', level: 'state', place: 'Pune', startDate: L.date(L.NOW + 9 * DAY), endDate: L.date(L.NOW + 10 * DAY), playerFee: 300, isDeleted: true, registeredTeams: [reg(8, 'order_gone')], ...base },
  );
  // a payment already recorded by verify-and-submit: the webhook's own row collides with it
  s.transactions = [{ _id: L.oid('64e000000000000000000001'), source: 'coach', type: 'team_submission', amount: 725, competition: L.oid(COMP), team: L.oid(T(7)), coach: L.oid(C(7)), paymentStatus: 'completed', description: 'Team submitted', metadata: { razorpay_payment_id: 'pay_dup' }, isDeleted: false, ...base }];
  return s;
}

const PUBLIC = '/api/public/payments/razorpay/webhook';
const PRIVATE = '/api/webhooks/razorpay';
const hmac = (secret, text) => crypto.createHmac('sha256', secret).update(text).digest('hex');
const event = (name, entity) => ({ entity: 'event', event: name, contains: ['payment'], payload: { payment: { entity } }, created_at: 1798446600 });
const pay = (order, id, amount, extra = {}) => ({ id, entity: 'payment', amount, currency: 'INR', status: 'captured', order_id: order, method: 'upi', ...extra });
/** A delivery: the body signed with `secret` (or the signature given), sent to `p`. */
const hook = (name, body, { secret = WEBHOOK_SECRET, signature, p = PUBLIC } = {}) => ({
  name, actor: 'razorpay', method: 'POST', path: p, body,
  sendHeaders: { 'X-Razorpay-Signature': signature !== undefined ? signature : hmac(secret, JSON.stringify(body)) },
});
const unsigned = (name, body) => ({ name, actor: 'razorpay', method: 'POST', path: PUBLIC, body });

const captured = (order, id = 'pay_wh1', amount = 72500) => event('payment.captured', pay(order, id, amount));
const STEPS = [
  // ---- the signature
  unsigned('no signature', captured('order_wh1')),
  hook('an empty signature', captured('order_wh1'), { signature: '' }),
  hook('signed with the key secret', captured('order_wh1'), { secret: KEY_SECRET }),
  hook('a short signature', captured('order_wh1'), { signature: 'abc123' }),
  hook('upper-case hex', captured('order_wh1'), { signature: hmac(WEBHOOK_SECRET, JSON.stringify(captured('order_wh1'))).toUpperCase() }),
  // ---- nothing to apply
  hook('an event it does not handle', event('order.paid', pay('order_wh1', 'pay_wh1', 72500))),
  hook('no event', { payload: { payment: { entity: pay('order_wh1', 'pay_wh1', 72500) } } }),
  hook('no order id', event('payment.captured', pay(undefined, 'pay_wh1', 72500))),
  hook('a blank order id', captured('')),
  hook('the payload is not an object', { event: 'payment.captured', payload: 'payment' }),
  // not JSON: express.json leaves req.rawBody unset, so the signature is over ''
  { name: 'not JSON, signed over nothing', actor: 'razorpay', method: 'POST', path: PUBLIC, raw: { type: 'text/plain', base64: Buffer.from('event=payment.captured').toString('base64') }, sendHeaders: { 'X-Razorpay-Signature': hmac(WEBHOOK_SECRET, '') } },
  { name: 'not JSON, signed over the text', actor: 'razorpay', method: 'POST', path: PUBLIC, raw: { type: 'text/plain', base64: Buffer.from('event=payment.captured').toString('base64') }, sendHeaders: { 'X-Razorpay-Signature': hmac(WEBHOOK_SECRET, 'event=payment.captured') } },
  hook('an order nobody has', captured('order_nope')),
  hook('an order on a deleted meet', captured('order_gone')),
  // ---- applied
  hook('captured', captured('order_wh1')),
  hook('captured, delivered again', captured('order_wh1')),
  hook('failed', event('payment.failed', pay('order_wh2', 'pay_wh2', 72500, { status: 'failed', error_code: 'BAD_REQUEST_ERROR' })), { p: PRIVATE }),
  hook('captured: padded payment id, amount a string', event('payment.captured', pay('order_wh3', '  pay_wh3 ', '35000'))),
  hook('captured: no payment id, no amount', event('payment.captured', { entity: 'payment', order_id: 'order_wh4' })),
  hook('captured: amount null, payment id a number', event('payment.captured', pay('order_wh5', 777, null))),
  hook('captured: amount not a number', event('payment.captured', pay('order_wh5', 'pay_wh5b', 'lots'))),
  hook('captured: a numeric order id (written, then not matched)', event('payment.captured', pay(12345, 'pay_wh6', 1000))),
  hook('captured: the payment recorded already', captured('order_dup', 'pay_dup', 72500)),
  hook('captured: padded order id (not trimmed for the lookup)', captured(' order_wh1 ', 'pay_wh1c')),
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
  await run('webhook', STEPS, { RAZORPAY_WEBHOOK_SECRET: WEBHOOK_SECRET, RAZORPAY_KEY_SECRET: KEY_SECRET }, ['competitions', 'transactions']);
  await run('webhook-keysecret', KEY_STEPS, { RAZORPAY_KEY_SECRET: KEY_SECRET }, []);
  await run('webhook-nosecret', NONE_STEPS, {}, []);
})().catch((e) => {
  console.error(e);
  process.exitCode = 1;
});
