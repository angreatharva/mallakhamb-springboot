# API specification (proposal)

Existing payment routes and their answers do not change. New routes sit under `/api/v1/payments` and use the
app's conventions: `{ success, data | error }`, role cookies, CSRF header.

## Your proposed endpoints

| Proposed | Decision |
|---|---|
| `POST /orders`, `/payment-intents`, `/payments` | One call: `POST /payments/orders` |
| `GET` of each | `GET /payments/orders/{id}` |
| `POST /payments/:id/verify` | Becomes `/refresh`: asks the provider, trusts nothing sent |
| `POST /payments/:id/capture` | Left out: use automatic capture; UPI has no separate capture step in Stripe's documentation, and Razorpay refunds uncaptured money after 3 days |
| `POST /payments/:id/cancel` | Kept |
| Refunds, transactions, settlements, reconciliation | Kept, for admins |
| `POST /webhooks`, `GET /webhooks` | Incoming webhooks per provider; the admin list shows received events |

## Payer

| Route | Who | Does |
|---|---|---|
| `POST /api/v1/payments/orders` | Coach, desk admin, Super Admin | Prices and opens an order, or returns the open one |
| `GET /api/v1/payments/orders/{id}` | Owner, meet admin, Super Admin | Status, for the waiting screen (every 3 s, slowing to 10 s) |
| `POST /api/v1/payments/orders/{id}/method` `{ method }` | Same | Closes the old QR or account and returns the new `action` |
| `POST /api/v1/payments/orders/{id}/refresh` | Same | Asks the provider now |
| `POST /api/v1/payments/orders/{id}/cancel` | Same | Only while no money is moving |

### Create an order

The client never sends an amount.

```http
POST /api/v1/payments/orders
Idempotency-Key: 5f0c2c0e-6a53-4a39-9d6c-0d3f7f1f8b11
```

```json
{ "purpose": "team_submission", "competitionId": "665f...", "teamId": "665e...", "method": "upi" }
```

```json
{
  "success": true,
  "data": {
    "id": "6770...",
    "status": "PENDING",
    "amountPaise": 250000,
    "currency": "INR",
    "lines": [{ "label": "Entry fee, 5 players", "amountPaise": 250000 }],
    "expiresAt": "2027-01-10T09:45:00Z",
    "testMode": false,
    "action": { "type": "upi_qr", "imageUrl": "https://..." }
  }
}
```

`method` is `upi`, `card`, `netbanking` or `bank_transfer`. `action.type` is `upi_qr`, `upi_app`, `bank_transfer`
(account number, IFSC, exact amount, last date), `redirect`, `provider_widget` or `none`, so the page does not know which
provider is behind it. A ₹0 total is refused; the existing resubmit route handles it.

## Admin

| Route | Who |
|---|---|
| `GET /api/v1/payments/transactions?competitionId&status&method&provider&from&to&q&cursor` | Meet admin, Super Admin |
| `GET /api/v1/payments/transactions/{orderId}` with attempts, refunds, events, webhooks | Same |
| `GET /api/v1/payments/summary?competitionId&from&to` | Same |
| `POST /api/v1/payments/refunds` `{ orderId, amountPaise, reason }` | Same, as a request |
| `POST /api/v1/payments/refunds/{id}/approve`, `/reject` | Super Admin |
| `GET /api/v1/payments/refunds/{id}` | Same as the order |
| `GET /api/v1/payments/settlements`, `/settlements/{id}` | Super Admin |
| `GET /api/v1/payments/reconciliation?match=…` | Super Admin |
| `POST /api/v1/payments/reconciliation/{lineId}/resolve` `{ note }` | Super Admin |
| `GET /api/v1/payments/webhook-events?status`, `POST /{id}/replay` | Super Admin |

## Provider webhooks

`POST /api/webhooks/{provider}`: no login, no CSRF, signature required. `/api/webhooks/razorpay` keeps its URL.
200 = saved; 401 = bad signature (as today); 500 = not saved, send again.

## Common rules

| Topic | Rule |
|---|---|
| Idempotency | `Idempotency-Key` required on order and refund creation. Same key and body → same answer. Same key, different body → 409. Kept 24 h |
| Ownership | A record of someone else's answers 404 |
| Pagination | `limit` (default 25, max 100) and `cursor` |
| Rate limits | Creating: 10 a minute per user. Status: 60 a minute. Webhook: high limit, alert first |
| Versions | `/v1`; additions are allowed, removals need `/v2` |
| OpenAPI | Added to the existing API document when built |

## Error codes

Business refusals reuse the existing error envelope; new codes go in the catalogue.

| Code | Status | Meaning |
|---|---|---|
| `VALIDATION_ERROR` | 400 | Existing |
| `PAYMENT_WINDOW_CLOSED` | 409 | Meet not taking entries |
| `NOTHING_TO_PAY` | 409 | Every player is paid for |
| `ORDER_NOT_CANCELLABLE` | 409 | Money may be moving |
| `IDEMPOTENCY_CONFLICT` | 409 | Key reused with other content |
| `REFUND_EXCEEDS_PAID` | 422 | |
| `SELF_APPROVAL` | 403 | Requester cannot approve |
| `PROVIDER_UNAVAILABLE` | 503 | Nothing was charged by this call; safe to retry with the same key |

## Provider interface

```java
interface PaymentProvider {
    String id();
    ProviderOrder createOrder(NewOrder order);
    Collection open(ProviderOrder order, Method method);  // QR, virtual account or hosted page
    void close(String collectRef);
    List<ProviderPayment> payments(String providerReference); // provider order, QR or account
    ProviderRefund refund(RefundRequest request);   // carries our idempotency key
    WebhookEvent readWebhook(byte[] rawBody, Map<String, String> headers); // throws if the signature is wrong
    List<SettlementLine> settlementLines(LocalDate day);
}
```

Adapters turn provider names and statuses into ours. Nothing outside an adapter may mention a provider; an
ArchUnit rule will check it. A second real provider may change this interface, and that is expected.
