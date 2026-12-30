# Project audit

Read from this repository on 2026-12-29 (`master` at `4199b71`). Payment flow detail is in
[EXISTING_PAYMENT_FLOW.md](EXISTING_PAYMENT_FLOW.md).

## Two backends exist

| | Node (`Server/`) | Spring Boot (`mallakhamb-backend/`) |
|---|---|---|
| Role | **Production today**; read-only copy here, from the old repo at `46781c7` | Its replacement |
| Payments | Live | All payment operations ported and matched to Node (K125–K128) |
| State | Serving users | On the standby server for automated end-to-end runs; cutover is Stage 8, not done |

A payment change made only here does not reach users. A production fix goes to the old repo and is then re-synced.

## Architecture

| Area | Finding |
|---|---|
| Frontend | React 19, Vite, React Router 7, Tailwind, axios, zod, react-hook-form. Own design system. |
| Node backend | Node 24, Express 4, Mongoose 8, Socket.IO 4; route → controller → service → repository, with a DI container |
| Java backend | Java 25, Spring Boot 4.2, Gradle; `:kernel`, `:engines`, `:app`; one package per module; modules talk only through `api` packages (ArchUnit) |
| Database | MongoDB, 26 Mongoose models (27 in the old repo at `f54329c`, which adds `PlayerPaymentOrder`). Registrations and their payment fields are **embedded** in `competitions.registeredTeams[]`; `transactions` is a separate list |
| Amounts | Meant to be rupees as `Number`; paise at the Razorpay boundary (but see F3) |
| Authentication | JWT in per-role httpOnly cookies, refresh tokens, CSRF double-submit plus a signed header for iPhones |
| Authorisation | Roles: player, coach, judge, admin, super admin; admins limited to their meets |
| API style | `/api/...` and `/api/v1/...`; `{ success, data \| error }` |
| Payment screens | `CoachPayment`, `DeskPayStep`, `SuperAdminAddPlayerPayment`; list in `AdminTransactions`; manual cash/refund lines in Fix → Entries |
| Audit | `auditlogs` for admin corrections; no dedicated history of a payment's status changes |
| Background work | No payment job in either backend. Java has a scheduled executor for certificates only |
| Database transactions | Node uses one in the Super Admin add-player path. No Spring transaction manager was found in Java |

## Deployment

Oracle Cloud (Mumbai): two app VMs (1 OCPU, 4 GB), one active and one warm standby, with automatic
failover in about 4 minutes. Three-member MongoDB replica set. Caddy for HTTPS, OCI Vault for
secrets, Object Storage and Atlas for backups, Grafana Cloud for alerts, including one for rejected
webhooks. Details: [deploy/oci/ARCHITECTURE.md](../../deploy/oci/ARCHITECTURE.md).

## Configuration

Payment settings: `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`,
`DISCOUNT_CODE_ENABLED`, `DISCOUNT_CODE`. Real values were not opened during this audit.

## Reusable as is

- Fee engine (`Fees` in Java, `payment.config.js` in Node): prices, late fees, paid places.
- Notification, audit and metrics modules; `AccessMatrix` for permissions.
- The local Razorpay stand-in used by contract tests (`RazorpayFake`, `razorpay-fake.js`).
- Secrets delivery through OCI Vault.

## Gaps that matter for payments

1. No record is kept when an order is created. Fixed in the old repo at `f54329c` and ported here (K169).
2. No recovery job asks the provider about unfinished orders.
3. No refund through the provider, no settlement import, no reconciliation.
4. No privacy, terms or refund page was found in `Web/src` or `Web/public`.
5. The page's content policy allows inline and evaluated scripts ([SECURITY_ARCHITECTURE.md](SECURITY_ARCHITECTURE.md#checkout-page)).
