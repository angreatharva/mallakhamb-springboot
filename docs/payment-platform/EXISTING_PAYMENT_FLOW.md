# Existing payment flow

This describes the flow **before** the fixes of 29 Dec 2026 (`46781c7`); line numbers refer to that version. The
Node copy and the Java port have since moved to `f54329c`: see [defects](#defects-found) for what changed.

## Checkout to confirmation

```mermaid
sequenceDiagram
  participant B as Browser
  participant S as Our server
  participant R as Razorpay
  participant DB as MongoDB
  B->>S: create-order
  S->>S: check window, price unpaid players
  S->>R: create order (notes: coach, meet, team)
  S-->>B: order id, public key
  Note over S,DB: nothing is saved here
  B->>R: checkout.js, customer pays
  R-->>B: order id, payment id, signature
  B->>S: verify-and-submit
  S->>S: check signature
  S->>R: fetch payment, fetch order
  S->>S: status, notes, not reused, amount
  S->>DB: submitted + paid + order id
  S->>DB: insert transaction
  S-->>B: success
  R->>S: webhook (any time)
  S->>DB: find registration by order id
```

## Entry points

| Flow | Routes | Pays for |
|---|---|---|
| Coach | `/api/coaches/payments/{create-order, verify-and-submit, resubmit, discount/validate, discount/redeem}` | A squad |
| Walk-in desk | `/api/desk/drafts/{id}/payment/{order, verify, resubmit, discount/quote, discount}` | The same, taken by an admin |
| Super Admin | `/api/superadmin/players/payment/{create, verify}` | One added athlete |
| Webhook | `/api/webhooks/razorpay`, `/api/public/payments/razorpay/webhook` | – |
| Reads | `/api/admin/transactions`, `/{id}`, `/summary`; `/api/superadmin/transactions` | – |
| Manual entry | `/api/superadmin/fix/entries/{meet}/{team}/money` | Cash or refund recorded, no money moved |

₹0 entries and the 100% discount code never reach Razorpay.

## What is already good

Server-side pricing; constant-time signature checks; the payment is fetched from Razorpay rather
than trusted from the browser; order notes tie a payment to a meet and coach; a unique index on
the payment id; signed webhooks over the raw body.

## Defects found

F1, F2 and F3 were reproduced on 2026-12-29 by running the real `PaymentService` at `46781c7` against a
throwaway in-memory MongoDB. The rest come from reading the code. The fixes were then ported to Java and compared
with the fixed Node over HTTP (K169 in `MIGRATION-STATUS.md`). **Whether they are deployed was not checked.**

| # | Defect | Old repo at `f54329c` | This repo: Node copy and Java |
|---|---|---|---|
| F0 | Every Razorpay webhook refused with 403 | Fixed, `56cff4d` | Fixed, K169 |
| F1 | Paid entry lost if the browser does not return | Fixed, `2465aba`; add-player in `f54329c` | Fixed, K169 |
| F2 | Late "failed" marks a paid team unpaid | Fixed, `2465aba` | Fixed, K169 |
| F3 | Amount stored in paise or rupees | Fixed, `2465aba`, with migration `019` for old rows | Fixed, K169 |
| F4 | Price recalculated after payment | Partly: the money is now recorded as Needs Review | Partly, the same |
| F5 | "Authorised" treated as paid | Fixed, `72be347` | Fixed, K170 |
| F6 | Paid, but the athlete cannot be added | Fixed, `f54329c`: rules are checked before payment | Fixed, K169 |
| F7 | Team withdrawn while a payment is in progress | Fixed, `72be347` | Fixed, K170 |
| F8 | Two payments confirmed at the same moment | Fixed, `72be347` | Fixed, K170 |

### F0. The webhook never got in (high)

The CSRF check refused Razorpay's requests because they carry no token. The first version of this audit missed
it, because the test called the service directly; our Node-Java comparison missed it because it always sent a token.
It now sends webhooks as Razorpay does: no cookies, no token.

### F1. A paid entry is lost if the browser does not come back (high)

`paymentOrderId` was written only after a successful browser verify (`coach.service.js:1409`), and the webhook
looks the entry up by that field. Reproduced: `No matching order found`, entry still `pending`, 0 transactions.
The fix saves every order before the coach can pay, and the webhook now submits the team.

**Find past cases:** compare captured payments in the Razorpay dashboard with `transactions`.

### F2. A late "failed" webhook can mark a paid team unpaid (medium)

The webhook overwrote the status without looking at the current one. Reproduced: `completed` became `failed`.

### F3. The stored amount is in paise or rupees depending on timing (medium)

Reproduced: 250000, then 2500 for the same payment. The desk's "Amount paid" could show 100 times too much.

### F4. Price is recalculated after payment (medium)

The squad is priced as it is *when the payment is confirmed*. If the squad changed, or the late fee started between quote
and payment, the entry is refused although the money was taken. The fix makes this visible to an admin.
A price frozen on the order would remove it.

### F5. "Authorised" is treated as paid (depends on a dashboard setting)

The browser path still accepts `authorized`. Razorpay refunds an authorised payment that is not captured
within 3 days [V]. If auto-capture was off, a team stayed paid after its money went back. The server now captures it
first, and refuses the entry if it cannot.

### F6. Paid, but the athlete cannot be added (low)

Add-player checked some rules only after payment, so a refusal left a charge with no athlete.

### F7. Team withdrawn while a payment is in progress (low, from reading the code)

A coach may withdraw while the payment is still pending. That deletes the entry **and its saved orders**. If the money
then arrives, the webhook finds nothing, answers 200 and only writes a log line, so no admin sees it.
The fix records it as Needs Review, from the notes on Razorpay's order.

### F8. Two payments confirmed at the same moment (very low, from reading the code)

"Already submitted" is checked on an earlier read, and the write does not repeat the check. Two different
payments for one team landing together could both be recorded as normal, so the duplicate is not flagged.
The fix makes "not already submitted" a condition of the write.

## Bringing the fixes here

Done (K169, K170). F4 is the one still open: a price frozen on the order would remove it.
