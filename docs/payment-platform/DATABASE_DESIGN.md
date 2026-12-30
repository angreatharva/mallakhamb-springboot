# Database design

MongoDB, because decision D1 keeps it and it is already a three-member replica set, which
multi-document transactions need. Diagram: [ER_DIAGRAM.md](ER_DIAGRAM.md).

## Rules

- Amounts are **whole paise** (`Long`), in fields ending in `Paise`, with `currency: "INR"`. Existing collections stay in rupees; conversion happens once, in `Money`.
- Times are UTC dates.
- Money writes use majority write concern.
- `payment_events` is insert only. Corrections are new rows.
- Provider ids are always stored with the provider's name.
- No athlete names or contact details: ids only.

## Collections to build

### `payment_orders`: what is being paid

| Field | Note |
|---|---|
| `_id`, `receipt` | Our ids; `receipt` is unique and at most 40 characters |
| `purpose` | `team_submission`, `player_add` |
| `competition`, `team`, `payer {type, id}`, `recordedBy` | |
| `amountPaise`, `currency` | Never changed after creation |
| `quote` | Frozen: players, fee each, late fee, fee phase |
| `provider`, `providerOrderId`, `environment` | `test` or `live` |
| `status`, `fulfilment`, `disputeStatus`, `capturedPaise`, `refundedPaise` | See [states](PAYMENT_STATE_MACHINE.md) |
| `openKey` | `competition:team:purpose` while open, removed at the end |
| `expiresAt`, `nextCheckAt`, `createdAt`, `updatedAt` | |

Indexes: unique `receipt`; unique partial `openKey` (one open order per team and purpose); unique partial
`provider + providerOrderId`; `competition + createdAt`; `status + nextCheckAt`.
For `player_add`, `openKey` also contains the draft athlete's key, so two athletes can be paid for at once.

### `payment_attempts`: each try

`order`, `provider`, `providerPaymentId`, `method`, `collectRef` (QR or virtual account id), `utr`, `status`, `amountPaise`, `errorCode`, `errorReason`, times.
Unique partial `provider + providerPaymentId`; indexes `order` and `provider + collectRef` (not unique: two transfers can reach one account).

### `payment_refunds`

`order`, `attempt`, `amountPaise`, `reason`, `requestedBy`, `approvedBy`, `status`, `idempotencyKey`, `providerRefundId`, times.
Unique `idempotencyKey`; unique partial `provider + providerRefundId`; index `order`.

### `payment_webhook_events`: inbox and work queue

`provider`, `eventId`, `type`, `rawBody`, `receivedAt`, `status` (`NEW`, `DONE`, `IGNORED`, `DEAD`), `attempts`, `leaseUntil`, `lastError`.
Unique `provider + eventId`; index `status + leaseUntil`. After 10 failures an event becomes `DEAD` and alerts.

### `payment_events`: the audit trail

`order`, `from`, `to`, `source` (`browser`, `webhook`, `recovery`, `admin`), `actor`, `reference`, `at`. Index `order + at`.

### `payment_settlement_lines`

One row per provider reconciliation line: `provider`, `entityId`, `type`, `settlementId`, `utr`, `creditPaise`, `debitPaise`,
`feePaise`, `taxPaise`, `settledAt`, `order`, `match` (`MATCHED`, `MISSING_HERE`, `AMOUNT_DIFFERS`, `DUPLICATE`), `resolution`.
Unique `provider + type + entityId + settlementId`.

## The 24 requested tables

| Requested | Decision |
|---|---|
| orders, payment_intents | One collection, `payment_orders`: for us they are always one to one |
| payments, payment_attempts | One collection, `payment_attempts` |
| refunds, webhook_events, audit_logs | Built (above); admin actions also go to the existing `auditlogs` |
| settlements, settlement_items, reconciliation_exceptions | `payment_settlement_lines`; a settlement is a group of lines, an exception is an unmatched line |
| reconciliation_runs | A log entry and a metric |
| idempotency_records | Unique keys on orders, refunds and events |
| disputes | A status on the order until there is a real case load |
| payment_methods, payment_providers, provider_accounts | Configuration |
| users, customers | Existing accounts |
| merchants, api_keys, webhook_endpoints, webhook_deliveries | Not now: we are the only merchant |
| ledger_accounts, ledger_entries | Not now, see below |

## Ledger

A double-entry ledger is needed when we **owe** money to others. While every rupee is our own entry fee,
orders, refunds and settlement lines already answer "what was paid, returned and received". If Q2 shows
that organisers are owed money, add `ledger_entries` first: balanced debits and credits, insert only,
corrections by reversal. In any case our records are **not a bank balance**; only the settlement and
the bank statement show what arrived.

## Existing data

`transactions` stays, with the same fields and API. A captured order writes one row there as today, in the
same database transaction, so current screens keep working. Old rows are not converted.
Payment records are kept as long as tax and dispute rules require; **ask the accountant for the period**.
