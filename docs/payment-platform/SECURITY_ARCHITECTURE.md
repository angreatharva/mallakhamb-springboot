# Security architecture

Design only. Threats and tests are in [THREAT_MODEL.md](THREAT_MODEL.md).

## Rules that do not bend

1. No card number, CVV, PIN, OTP or UPI PIN ever reaches our servers, logs or database.
2. The browser is never proof of payment. Only a verified webhook or our own call to the provider is.
3. The server sets the price, freezes it on the order, and compares it with what was paid.
4. Every change to money or status writes an audit event in the same database transaction.

## Controls against the 14 mandatory rules

| Rule | Today | PayCore |
|---|---|---|
| 1. No CVV, PIN, OTP | Met | Reject and never log unexpected card-like fields |
| 2–3. Provider-hosted cards | Met | Unchanged |
| 4. No secrets in the browser | Met: only the public key id is sent | Unchanged |
| 5. Webhook signatures | Met; falls back to the key secret when unset | **No fallback**: refuse to start without a webhook secret |
| 6. Idempotency | Partial: unique payment id | Key on every money-changing call; unique event id |
| 7. Unchangeable audit | Missing for payments | `payment_events`, insert only |
| 8. Encryption | HTTPS to users; Vault for secrets; database traffic and disk **to be confirmed** | Same, plus raw webhooks stored with restricted access |
| 9. Least privilege | Roles exist | New permissions below |
| 10. Replay | Partial | Unique event id; old events cannot move a final state back |
| 11. Rate limits | Coach routes are limited; desk order and verify, and the webhook, are not | Limit by size and rate, generous enough for retries |
| 12. Redacted logs | Needs a payment-specific check | Log ids and statuses only; test it |
| 13. Secrets | OCI Vault | One set per environment; rotation steps in the [runbook](OPERATIONS_RUNBOOK.md) |
| 14. Backup and recovery | In place and drilled | After a restore, re-ask the provider about recent orders |

## Permissions

| Action | Coach | Admin (own meets) | Super Admin |
|---|---|---|---|
| Pay and see own payments | ✔ | At the desk | ✔ |
| See payments of a meet | – | ✔ | ✔ |
| Ask for a refund | – | ✔ | ✔ |
| Approve a refund | – | – | ✔ and not the person who asked |
| Resolve a mismatch, replay a webhook | – | – | ✔ |
| Change provider for a meet | – | – | ✔, audited |

Refund approval needs a recent password check. If only one Super Admin exists, two-person approval is
impossible; use a small per-refund limit instead and send an email for every refund.

## Webhooks

1. Read the raw body, at most 1 MB.
2. Check the signature over those exact bytes, in constant time.
3. Save the event with a unique `(provider, eventId)`. If saving fails, answer 500 so it is sent again.
4. Answer 200, then process it.
5. Processing asks the provider for the current status rather than trusting the message alone.

## Checkout page

- `Web/index.html` allows `'unsafe-inline'` and `'unsafe-eval'` scripts. On a payment page that weakens
  protection against injected scripts, which PCI asks embedding merchants to address. Remove both for
  production builds, starting with the payment page.
- Prefer **redirecting** to the provider for cards. If the embedded window stays, get Razorpay's written
  confirmation of its script protection.
- Load no analytics or third-party script on the payment page.

## Keys

Separate test and live keys. The app refuses to start if a live key is used outside production, or a
test key or the sandbox provider is used in production. Real keys are never needed by tests or by Claude.

## Before launch

Independent penetration test covering the payment routes, refunds, webhook and dashboard. Findings
rated high or above are fixed and retested.
