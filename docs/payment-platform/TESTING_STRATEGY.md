# Testing strategy

**No test uses live keys or real money.** Tests run on local MongoDB and the sandbox or the existing Razorpay stand-in.

## Levels

| Level | Covers | Tool |
|---|---|---|
| Unit | States, amounts, signatures | JUnit |
| Integration | Real MongoDB: unique keys, transactions, concurrency | JUnit, replica set (transactions need one) |
| Adapter | Razorpay requests and webhooks | Extended `RazorpayFake` |
| Unchanged routes | Old payment routes still match Node | Existing contract oracles |
| End to end | Checkout, desk, dashboard | Playwright |
| Provider test mode | Real sandbox with test keys, on staging | By hand, with a checklist |
| Load, security, recovery | See below | Existing scripts; outside reviewer |

## Sandbox adapter

Chooses the outcome from the order: success, failure, pending, timeout, late success, duplicate or out-of-order
webhooks, refund failure, outage. Every sandbox order has `environment: test`, a visible **TEST** label on each
screen and receipt, and is left out of totals. The app refuses to start with it in production.

## Required scenarios

| # | Scenario | Must happen |
|---|---|---|
| 1 | Success | Order CAPTURED, team submitted, one transaction |
| 2 | Failure | Attempt FAILED, order can be retried |
| 3 | Pending | "Still checking" screen; no success shown |
| 4 | Provider timeout | No second provider order |
| 5 | Duplicate request | Same order returned |
| 6 | Duplicate webhook | One effect |
| 7 | Bad signature | 401, nothing saved as an event |
| 8 | Delayed webhook | Applied correctly |
| 9 | **Success after the browser is gone** (F1) | Completed by webhook alone, and by recovery job alone |
| 10 | Failure after redirect | Shown as failed; no entry |
| 11 | Refund | PROCESSED, totals correct |
| 12 | Partial refunds | Sum never above the amount paid |
| 13 | Refund failure | FAILED, alert, may be retried |
| 14 | Reconciliation mismatch | Listed with its reason |
| 15 | Provider outage | Clear message, open orders recover |
| 16 | Database failure | Webhook gets 500 and is accepted on resend; no half-written payment |
| 17 | 50 concurrent requests | One open order, one capture |
| 18 | Invalid transitions | Every pair not in the table is refused |
| 19 | Not logged in | 401 |
| 20 | Wrong role, other team's order | 403 / 404 |
| 21 | Failed event after capture (F2) | Stays CAPTURED |
| 22 | Paise and rupees (F3) | Same amount on every path |
| 23 | Squad edited while paying (F4) | `NEEDS_ATTENTION`, money not lost |
| 24 | Crash between saving and answering | Restart finishes the work |
| 25 | Webhook first, browser second | Both succeed |
| 26 | Signed webhook through the full HTTP stack, no cookies (F0) | Accepted; other routes still need CSRF |
| 27 | Bank transfer of too little or too much | `NEEDS_ATTENTION`, amount recorded |
| 28 | Money on an expired or replaced QR or account | Recorded; completed if still valid, else `NEEDS_ATTENTION` |
| 29 | Team withdrawn, then the money arrives (F7) | Recorded for a person, never only logged |
| 30 | Two different payments for one team at once (F8) | One completes, the other is `NEEDS_ATTENTION` |

## Load and recovery

Load target: the busiest known meet × 5, measured on the VM shape (that figure is still needed). A burst of
webhooks must be saved without slowing live scoring. Recovery: kill the app at each step of a payment and a
refund, and fail over between servers during open orders.

## Done means

All scenarios pass, old contract tests are unchanged, no sensitive value appears in logs, and the independent
review has no open high finding.
