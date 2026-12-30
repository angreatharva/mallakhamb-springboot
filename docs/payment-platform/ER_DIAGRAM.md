# ER diagram

Fields and indexes are in [DATABASE_DESIGN.md](DATABASE_DESIGN.md). `COMPETITIONS`, `TEAMS`, `COACHES`,
`TRANSACTIONS` and `AUDITLOGS` already exist.

```mermaid
erDiagram
  COMPETITIONS ||--o{ PAYMENT_ORDERS : "fees for"
  TEAMS ||--o{ PAYMENT_ORDERS : "entry of"
  COACHES ||--o{ PAYMENT_ORDERS : "pays"
  PAYMENT_ORDERS ||--o{ PAYMENT_ATTEMPTS : "tried by"
  PAYMENT_ORDERS ||--o{ PAYMENT_REFUNDS : "returned by"
  PAYMENT_ATTEMPTS ||--o{ PAYMENT_REFUNDS : "refunds"
  PAYMENT_ORDERS ||--|{ PAYMENT_EVENTS : "history"
  PAYMENT_ORDERS |o--o{ PAYMENT_WEBHOOK_EVENTS : "reported by"
  PAYMENT_ORDERS |o--o{ PAYMENT_SETTLEMENT_LINES : "settled in"
  PAYMENT_ORDERS ||--o| TRANSACTIONS : "shown as"
  PAYMENT_REFUNDS ||--o{ AUDITLOGS : "approved in"

  PAYMENT_ORDERS {
    ObjectId _id PK
    string receipt UK
    string openKey UK
    long amountPaise
    string provider
    string providerOrderId
    string status
    string fulfilment
  }
  PAYMENT_ATTEMPTS {
    ObjectId _id PK
    ObjectId order FK
    string providerPaymentId
    string method
    string status
  }
  PAYMENT_REFUNDS {
    ObjectId _id PK
    ObjectId order FK
    long amountPaise
    string idempotencyKey UK
    string status
  }
  PAYMENT_WEBHOOK_EVENTS {
    ObjectId _id PK
    string provider
    string eventId
    string status
  }
  PAYMENT_EVENTS {
    ObjectId _id PK
    ObjectId order FK
    string from
    string to
    string source
  }
  PAYMENT_SETTLEMENT_LINES {
    ObjectId _id PK
    string settlementId
    string utr
    long feePaise
    string match
  }
```
