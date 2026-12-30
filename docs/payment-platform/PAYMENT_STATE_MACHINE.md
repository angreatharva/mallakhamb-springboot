# Payment states

One list of 13 states cannot describe a payment that is, say, partly refunded *and* disputed. So the
states are split over four records. Every state you asked for is covered.

| Your state | Where it lives |
|---|---|
| CREATED, PENDING, PROCESSING, AUTHORIZED, CAPTURED, CANCELLED, EXPIRED | Order |
| FAILED | Attempt. An order can be retried after a failed attempt |
| SUCCESS | Not stored: it means the same as CAPTURED, and two names invite bugs |
| REFUND_PENDING, PARTIALLY_REFUNDED, REFUNDED | Worked out from the refund records |
| DISPUTED | A separate dispute status |

## Order

```mermaid
stateDiagram-v2
  [*] --> CREATED: saved before calling the provider
  CREATED --> PENDING: provider order exists
  PENDING --> PROCESSING: customer approved, result unknown
  PENDING --> AUTHORIZED
  PROCESSING --> AUTHORIZED
  PENDING --> CAPTURED
  PROCESSING --> CAPTURED
  AUTHORIZED --> CAPTURED
  PROCESSING --> PENDING: attempt failed, may retry
  AUTHORIZED --> PENDING: authorisation dropped
  CREATED --> CANCELLED
  PENDING --> CANCELLED
  CREATED --> EXPIRED
  PENDING --> EXPIRED
  EXPIRED --> CAPTURED: late success
  CANCELLED --> CAPTURED: late success
  CAPTURED --> [*]
```

**CAPTURED never goes back.** Money leaving is a refund or a dispute, not an undo.
An order in PROCESSING or AUTHORIZED cannot be cancelled or expired, because money may be moving.

**Attempt:** `PENDING → PROCESSING → AUTHORIZED → CAPTURED`, or `FAILED` from any state before CAPTURED.
`FAILED → AUTHORIZED` and `FAILED → CAPTURED` are allowed: late success is real, up to 3 days.

**Refund:** `REQUESTED → APPROVED → PENDING → PROCESSED`, or `REJECTED`, or `FAILED`.
The sum of refunds that are not rejected or failed may not exceed the captured amount.

**Entry (fulfilment):** `WAITING → DONE`, or `NEEDS_ATTENTION` when money arrived but the entry cannot be
completed: squad changed, meet closed, second payment for the same team. A person then applies it or refunds it.

## How a change is made

In one database transaction: update the order **only if it is still in the expected state**, insert the
event, and complete the entry. If nothing matched, reload: already there means success; not allowed means
the event is recorded, ignored and alerted. The amount and currency must equal the order's, otherwise the
entry goes to `NEEDS_ATTENTION`.

Browser, webhook and recovery job all call this same function, so their order does not matter.

## Difficult cases

| Case | Result |
|---|---|
| Browser never returns | Webhook or recovery job completes it |
| Webhook and browser together | One wins, the other sees "already done" |
| Failed event after capture | Attempt updated, order stays CAPTURED |
| Two tabs | Both get the same open order |
| Paid after expiry | CAPTURED; entry completed if still valid, else `NEEDS_ATTENTION` |
| Second capture for one team | `NEEDS_ATTENTION`, refund suggested |
| Bank transfer of the wrong amount | Attempt CAPTURED for what arrived, entry `NEEDS_ATTENTION`; the order's price never changes |
| Customer changes method | Old QR or account closed first; money arriving there is a late success |
| Team withdrawn before the money arrives | `NEEDS_ATTENTION`: the order does not live inside the entry |
| Our create-order call times out | Look up by our receipt before creating another |
| Refund call times out | Repeat with the same key |

## Recovery job

Runs on the active server. For orders still open it asks the provider after 2, 10 and 30 minutes, then
hourly, until 3 days after the last attempt or, for a bank transfer, after the order's last date. It stops at a final answer.
