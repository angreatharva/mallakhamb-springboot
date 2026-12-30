# Razorpay coupling and migration

## Where Razorpay is built in

| Layer | Place | Plan | Effort |
|---|---|---|---|
| Server calls | `razorpay.gateway.js` / `RazorpayGateway.java` | Already in one file; becomes the adapter | Low |
| Business code | `coach.service.js`, `super-admin.service.js` / `TeamPayments`, `PlayerAdditions` | Reads Razorpay field names, statuses and notes; move to neutral types | **Medium: the main work** |
| Webhook | `payment.service.js` / `PaymentWebhooks`; provider name in the URL | Keep the URL; route into the inbox | Medium |
| API contract | `razorpayKeyId`, `razorpay_order_id`, `razorpay_payment_id`, `razorpay_signature` | Keep for old clients; new routes use neutral names | Medium |
| Database | `paymentGateway` allows only `razorpay`; `metadata.razorpay_*`; unique index on `metadata.razorpay_payment_id` | Leave old rows alone; new collections are neutral | Low |
| Web | `CoachPayment`, `DeskPayStep`, `SuperAdminAddPlayerPayment` (its own copy of the script loader), `AdminTransactions` columns | One checkout component for all three | Medium |
| Browser policy | Razorpay hosts in `Web/index.html` and `security.middleware.js` | Add hosts per provider | Low |
| Operations | Env names, one alert, dashboards, go-live checklist | Extend | Low |

The generated `PaymentGateway` enum and contract oracles come from Node. New provider names must be
added without editing generated files by hand.

## What does not migrate

- **Old payments stay at Razorpay.** Refunds, disputes and receipts for them go through the account
  that took the money, so that account and its keys must stay active.
- Payment ids are per provider. Every new record stores the provider next to the id.
- Razorpay refuses normal refunds on payments older than six months [V].

## Staged plan

| Step | Change | Move on when | Go back by |
|---|---|---|---|
| 1 | Fixes F0–F3 and F6 live in Node, and ported to Java | Tests pass; one real payment confirmed by webhook alone | Previous release |
| 2 | PayCore with the sandbox adapter, not reachable in production | All scenarios in [TESTING_STRATEGY.md](TESTING_STRATEGY.md) pass | Nothing to undo |
| 3 | PayCore + Razorpay in test mode on staging | Full run, including closed browser and refund | Switch off |
| 4 | One low-value live payment and its refund, with your approval | Appears in the settlement with the right fee | Switch off |
| 5 | One small meet | No unexplained mismatch; success rate not lower than the previous meet | Switch off; open orders finish where they started |
| 6 | All meets | Two clean meets | Same |
| 7 | Optional second provider, one meet at a time | Same checks | Routing back to Razorpay |
| 8 | Remove old code | Your explicit approval, and no refundable or disputed old payments | – |

## Rules for switching

- The provider is chosen **when the order is created** and stored on it. Changing the setting never moves an open order.
- The switch is per meet, set by a person, and audited. There is no automatic failover to another provider: a timeout does not prove the first charge failed, and retrying elsewhere can charge twice.
- Old routes keep working until no client uses them.
- Success rate is compared per method. A single small meet is too little data to prove a small difference.
