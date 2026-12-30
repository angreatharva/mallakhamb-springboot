# Razorpay feature analysis

Based on public documentation and our own integration code. **Not done:** no dashboard login, no
sandbox payment, and no screen-by-screen walk through the live checkout, so the interface and
dashboard notes below are weaker than the API notes.

**REA was not used.** It is for analysing software you own or are authorised to examine. Razorpay's
documented APIs answer what we need, and copying their implementation is out of scope.

## Features and our choice

| Feature | Evidence | Build? |
|---|---|---|
| Orders, several attempts, one success | [V] [Orders](https://razorpay.com/docs/payments/orders/) | Yes |
| Standard checkout (UPI, cards, net banking, wallets) | [V] our code | Keep for non-UPI |
| Custom checkout library | [V] [Custom](https://razorpay.com/docs/payments/payment-gateway/web-integration/custom/) | Option for UPI apps |
| Server-to-server integration | [V] [S2S](https://razorpay.com/docs/payments/payment-gateway/s2s-integration/) lists PCI DSS certification as a prerequisite | **No** |
| UPI QR codes, single use, fixed amount, expiry 2 min – 2 h | [V] [QR API](https://razorpay.com/docs/api/qr-codes/create/); enabled on request | Yes, if enabled |
| Virtual accounts (Smart Collect) | [V] [Smart Collect](https://razorpay.com/docs/payments/smart-collect/); enabled on request; not for the "Individuals" category | Later, for large transfers |
| Refunds, full and partial | [V] [Refunds](https://razorpay.com/docs/api/refunds/) | Yes |
| Settlement reconciliation | [V] [Recon](https://razorpay.com/docs/api/settlements/fetch-recon/) | Yes |
| Payment links | [V] seen in the event list | Later |
| Split payments (Route) | [V] 0.25% extra | Only if Q2 needs it |
| Disputes | [V] events | Show and alert; answer in Razorpay's dashboard |
| Dashboard, customers, analytics, API keys, roles, reports, audit logs | [A] not inspected | Our own version of what we need |
| Subscriptions, EMI, payouts, invoices, international | [V] listed | Not needed for entry fees |

## User journeys

1. **Pay:** press pay → choose method → approve in the UPI app or bank page → result → our server confirms.
2. **Failed attempt:** error shown → retry on the same order (our settings: up to 3 retries, 15-minute limit).
3. **Closed window:** checkout reports "dismissed", but the payment may still succeed later.
4. **Refund:** merchant starts it → `pending` → `processed` or `failed`.

**Patterns worth having, in our own design:** amount always visible, method before details, QR on
desktop and app on phone, a separate "still checking" state, retry without starting over.
Responsiveness and accessibility of Razorpay's checkout were not tested.

## Payment life cycle

```mermaid
stateDiagram-v2
  [*] --> created
  created --> authorized
  created --> failed: error or 10 min without a bank reply
  failed --> authorized: late success, up to 3 days
  authorized --> captured
  authorized --> refunded: not captured in 3 days
  captured --> refunded
```

[V] [Payments](https://razorpay.com/docs/payments/payments/) and
[late authorisation](https://razorpay.com/docs/payments/payments/late-authorisation/) (under 0.5% of payments).
**Consequence:** "failed" is not final.

## API facts

| Topic | Fact |
|---|---|
| Base and login | `https://api.razorpay.com/v1`, Basic auth with key id and secret; same URL for test and live [V] |
| Orders | Create, fetch, list, update, and `GET /orders/:id/payments`, the call our recovery job needs [V] |
| Refund | `POST /payments/:id/refund`; [`X-Refund-Idempotency`](https://razorpay.com/docs/api/refunds/normal-refunds-idempotent), at least 10 characters; same key with a different body is refused [V] |
| Refund states | `pending`, `processed`, `failed` [V] |
| Order creation | No idempotency header found in the docs. Assume a retry can make a second order |
| Errors | `error.{code, description, field, source, step, reason, metadata}` [V] |
| Versions | In the path only (`v1`, `v2`) [V] |
| Rate limits | 429 with back-off advised [S]; no number found |
| Recon fields | `fee`, `tax`, `credit`, `debit`, `settlement_id`, `settlement_utr`, `order_id`, `method`, `dispute_id` [V] |

## Webhooks

[V] [Overview](https://razorpay.com/docs/webhooks/), [validation](https://razorpay.com/docs/webhooks/validate-test/),
[events](https://razorpay.com/docs/webhooks/all/):
HMAC-SHA256 of the raw body; `x-razorpay-event-id` identifies duplicates; order is not guaranteed;
non-2xx is retried with back-off for 24 hours and then the webhook is **disabled**.

| Event | Today | PayCore |
|---|---|---|
| `payment.captured` | Handled | Confirm the order |
| `payment.failed` | Handled | Close the attempt, not the order |
| `payment.authorized` | Ignored | Mark authorised, start checking |
| `payment.pending`, `order.paid` | Ignored | Trigger a status check |
| `qr_code.credited`, `qr_code.closed` | Ignored | Confirm or expire a QR attempt |
| `refund.created`, `.processed`, `.failed` | Ignored | Update the refund |
| `payment.dispute.*` | Ignored | Flag and alert |
| `settlement.processed` | Ignored | Start reconciliation |
| Everything else | Ignored | Stored, not acted on |

## Failure cases to design for

Webhook before the browser; browser only; webhook only; neither; duplicates; failed after captured;
two tabs paying two orders; payment after expiry; our timeout while Razorpay created the order;
refund accepted but our server crashed. The answers are in [PAYMENT_STATE_MACHINE.md](PAYMENT_STATE_MACHINE.md).

## Unknown

1. Is auto-capture on in our account?
2. Which events is our live webhook subscribed to?
3. Is the QR API available to us, and at which rate on our own page?
4. How long does Razorpay wait for our webhook reply?
5. What does our contract charge? List prices are used in these documents.
