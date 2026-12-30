# PayCore: plan and decisions

**Status:** planning only, 2026-12-29, branch `payment-gateway`. No application code has changed.
Nothing here is legal advice or a compliance certificate.

PayCore is our own payment layer: our checkout page, order and payment records,
refunds, webhook handling, reconciliation and dashboard. An authorised payment
aggregator (PA) or bank still moves the money.

## Recommendation

1. **The December payment fixes are done first.** The lost-payment defects are fixed in the old repo and in
   Java (K169, K170). One is partly open: a price recalculated after payment ([F4](EXISTING_PAYMENT_FLOW.md#defects-found)).
2. **Build PayCore as a bigger `payment` module inside the Spring Boot backend**, not
   as a separate service. There is one merchant, one database and a 1-OCPU server.
3. **Keep Razorpay as the first provider**, behind an interface. Add a second provider
   only when there is a signed account and a price reason.
4. **Do not try to become a payment aggregator.** It needs RBI authorisation and ₹15 crore net worth.
5. **Do not expect the software to cut fees.** The provider still charges on every payment.
   Fees fall by changing method or contract; see [costs](#costs).

## Documents

| Topic | File |
|---|---|
| **UPI, QR, cards and bank transfer** | [PAYMENT_RAILS_PLAN.md](PAYMENT_RAILS_PLAN.md) |
| Repository audit | [PROJECT_AUDIT.md](PROJECT_AUDIT.md) |
| Current flow and defects | [EXISTING_PAYMENT_FLOW.md](EXISTING_PAYMENT_FLOW.md) |
| Dependencies | [DEPENDENCY_MAP.md](DEPENDENCY_MAP.md) |
| Razorpay coupling and migration | [RAZORPAY_MIGRATION_ANALYSIS.md](RAZORPAY_MIGRATION_ANALYSIS.md) |
| Razorpay features | [RAZORPAY_FEATURE_ANALYSIS.md](RAZORPAY_FEATURE_ANALYSIS.md) |
| Providers compared | [COMPETITOR_ANALYSIS.md](COMPETITOR_ANALYSIS.md) |
| Regulation | [REGULATORY_ASSESSMENT.md](REGULATORY_ASSESSMENT.md) |
| Security design | [SECURITY_ARCHITECTURE.md](SECURITY_ARCHITECTURE.md) |
| Threats | [THREAT_MODEL.md](THREAT_MODEL.md) |
| Database | [DATABASE_DESIGN.md](DATABASE_DESIGN.md), [ER_DIAGRAM.md](ER_DIAGRAM.md) |
| States | [PAYMENT_STATE_MACHINE.md](PAYMENT_STATE_MACHINE.md) |
| API | [API_SPECIFICATION.md](API_SPECIFICATION.md) |
| Tests | [TESTING_STRATEGY.md](TESTING_STRATEGY.md) |
| Infrastructure | [DEPLOYMENT_ARCHITECTURE.md](DEPLOYMENT_ARCHITECTURE.md), [ENVIRONMENT_VARIABLES.md](ENVIRONMENT_VARIABLES.md) |
| Operations (draft) | [OPERATIONS_RUNBOOK.md](OPERATIONS_RUNBOOK.md) |

**Evidence labels:** **[V]** read on the provider's or regulator's own page, or in this
repository. **[S]** secondary source only. **[A]** assumption. Web pages were read through a
summarising tool on 2026-12-29, so recheck exact wording before signing or filing anything.

## Architecture

```mermaid
flowchart LR
  subgraph Browser
    C[Our checkout page]
    D[Admin dashboard]
  end
  subgraph App["Spring Boot app, payment module"]
    API[Payment API]
    CORE[Payment core: orders, states, refunds]
    INBOX[Webhook inbox]
    SWEEP[Recovery and reconciliation job]
    PORT{{PaymentProvider}}
  end
  DB[(MongoDB replica set)]
  C --> API
  D --> API
  API --> CORE
  INBOX --> CORE
  SWEEP --> CORE
  CORE --> DB
  CORE --> PORT
  SWEEP --> PORT
  PORT --> RZP[Razorpay adapter]
  PORT --> SBX[Sandbox adapter]
  PORT -. later .-> P2[Second provider]
  RZP -->|signed webhook| INBOX
  C -->|cards, net banking: provider-hosted| RZP
```

### Decisions

| # | Decision | Why | Rejected |
|---|---|---|---|
| P1 | A module in the existing app | One merchant, one team; the payment record and the registration must agree | Separate service: another deploy, failover and network hop |
| P2 | Java / Spring Boot, not Node | This repo exists to replace the Node backend; building in Node means building twice | Node now, ported later |
| P3 | MongoDB with multi-document transactions | Already a 3-member replica set; decision D1 keeps MongoDB | A second database for payments |
| P4 | One `PaymentProvider` interface | The engineering standards allow an interface for an external system | Provider conditions in business code |
| P5 | Cards and net banking stay provider-hosted | Keeps card data off our systems | Own card form: full PCI DSS scope |
| P6 | Work queue = a MongoDB collection with leases | Low volume; no new server to run | Redis, Kafka or RabbitMQ |
| P7 | No self-hosted Hyperswitch | Apache-2.0 and capable, but needs PostgreSQL and Redis, about 30 containers in one listing [S]; our VMs have 1 OCPU / 4 GB | Revisit at 3+ providers |

### Stack

Java 25, Spring Boot 4.2, MongoDB, the JDK HTTP client (as `RazorpayGateway` uses now),
React 19 + Vite with the existing design system, Prometheus metrics into Grafana.
**No new runtime dependency** is planned.

## Scope of the 18 modules

| Module | Now | Later, when | Note |
|---|---|---|---|
| Payment core, orders, transactions | ✔ | | |
| Checkout engine | ✔ | | UPI and QR first, then hosted cards, then bank transfer |
| Payment method manager | ✔ | | A config list, not a module |
| Provider adapters | ✔ | | Razorpay and Sandbox |
| Webhook engine (incoming) | ✔ | | |
| Refund manager | ✔ | | Needs a refund policy (Q6) |
| Reconciliation, settlement tracking | ✔ | | Razorpay's recon API returns fee, tax and bank reference per payment |
| Admin dashboard, analytics, audit logs | ✔ | | Extends the Transactions page and `auditlogs` |
| Notifications | ✔ | | Reuses the notification module |
| Customer management | | Probably never | Coaches are already the customers |
| Merchant management, API keys, outgoing webhooks | | Another organisation integrates with us | Selling this to others changes the legal position |
| Fraud and risk | | Real abuse appears | Rate limits and alerts now |
| Double-entry ledger | | We owe money to someone else (Q2) | See [DATABASE_DESIGN.md](DATABASE_DESIGN.md#ledger) |

## Checkout and dashboard features

**Checkout:** order summary with the fee breakdown, UPI QR on desktop, UPI app on phones, a button
to the provider's page for cards and net banking, bank transfer for large amounts, live "waiting for payment" status, clear
success / failed / still-checking screens, retry on the same order, 360 px and keyboard support.
Typing a UPI ID ("collect") is not offered: it was withdrawn on 28 Feb 2026 with exceptions [V].

**Dashboard:** collected, pending, failed, refunded, success rate, by method, by provider;
payment list with search; payment detail with attempts, webhooks, refunds and audit trail;
"needs attention" queue; settlements and mismatches; webhook health.

## Phases

Times are my working time in sessions like this one, a rough estimate. Outside waits
usually decide the date.

| Phase | Result | My time | Waits on |
|---|---|---|---|
| 0. Copy the December fixes here and port them to Java | Done and merged (K169, K170) | Done | Nothing |
| 1. Core + sandbox | Orders, states, inbox, recovery job, sandbox adapter, tests | 3–5 h | Q1, Q3 |
| 2. Razorpay adapter | Same Razorpay, now behind PayCore, in test mode | 1–2 h | Test keys and webhook secret on staging |
| 3. Checkout + dashboard | New pages behind a switch | 3–5 h | Your design review |
| 4. Refunds + reconciliation | Refunds from the dashboard, daily matching | 2–3 h | Refund policy |
| 5. Security review | Independent report, fixes | 1–2 h of fixes | An outside reviewer |
| 6. Rollout | One small meet, then all | under 1 h per step | A real meet each time |
| 7. Bank transfer | Virtual account per order | 1–2 h | Smart Collect enabled; can move earlier |
| 8. Direct bank or second provider | Optional | 3–4 h | Account, KYC, contract |

## Costs

**Per ₹1,00,000 collected**, list prices, 18% GST on the fee included:

| Route | Rate | Cost | Saved vs today |
|---|---|---|---|
| Razorpay standard, UPI included | 2% [V] | ₹2,360 | – |
| PhonePe list price | 1.99% [S] | ₹2,348 | ₹12 |
| Cashfree standard | 1.95% [V] | ₹2,301 | ₹59 |
| Razorpay UPI QR | 0.99% [V] | ₹1,168 | **₹1,192** |
| Razorpay bank transfer, as 20 payments of ₹5,000 | 1% or ₹10, whichever is lower [V] | ₹236 | **₹2,124** |
| Cashfree new-merchant offer, to 31 Mar 2027 or ₹20 lakh | 0% + GST on 1.95% [V] | ₹351 | ₹2,009 |

- Razorpay enables the QR API on request, and whether 0.99% applies to a QR on our own checkout is **unconfirmed**. Ask before building on it.
- Break-even: each ₹1,00,000 a year of extra cost needs about **₹84 lakh** a year moved to QR to pay back.
- A 0.4% UPI bank charge above ₹2,000 was announced for 15 Oct 2026, then deferred with no date [S]. It would raise these figures.

**Running cost:** no new infrastructure is planned (existing VMs, database, Grafana).
**Quotes needed:** independent security review, legal opinion on Q2, any provider contract.

## Main risks

| Risk | Answer |
|---|---|
| Money taken, entry not recorded | Fixed in the old repo and in Java (K169). Then the recovery job |
| Collecting fees for other organisers without a proper split | Legal opinion before launch (Q2) |
| Slowing or destabilising the Java cutover | No PayCore code merged to `master` before cutover (Q1) |
| Scope growth to a Razorpay clone for one merchant | The scope table above |
| RBI consolidated its payment rules in Nov–Dec 2026 | Recheck [REGULATORY_ASSESSMENT.md](REGULATORY_ASSESSMENT.md) before go-live |
| Two providers double the reconciliation work | One provider until there is a price reason |

## Questions for approval

| # | Question | Recommendation |
|---|---|---|
| Q1 | When does PayCore code start? `CLAUDE.md` says this repo has one job and wire contracts do not change. | Phase 0 is done; PayCore code after the Java cutover, on this branch |
| Q2 | Whose bank account receives entry fees when another organisation hosts a meet through `/host-competition`? | If theirs, use the provider's split settlement and get legal advice |
| Q3 | Approve the reduced scope above? | Yes |
| Q4 | When a payment is confirmed only by webhook, should the team be submitted automatically? | Yes. The December fix already does this when the amount matches, and otherwise marks it Needs Review |
| Q5 | How much is collected a year, and what share is UPI? | Needed to judge a second provider |
| Q6 | Fees are non-refundable today. Which cases do we refund? | Duplicate payments, cancelled meets, payments we cannot apply |
| Q7 | Will you send Razorpay and the bank the [questions in the rails plan](PAYMENT_RAILS_PLAN.md#what-you-need-to-ask-for)? | Yes; only the account owner can |
| Q8 | Who does the independent security review? | An outside firm; your choice |
