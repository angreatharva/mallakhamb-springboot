# Threat model

**Protects:** money, the payment record, customers' details, provider keys, refund rights.
**Trust boundaries:** browser → API; provider → webhook; app → provider; admin → refunds; app → database.

| # | Threat | Likely? | Harm | Control | Test |
|---|---|---|---|---|---|
| T1 | Paid but not recorded | Fixed in the old repo and in Java (K169) | High | Save order first; webhook inbox; recovery job | Close the browser after paying |
| T2 | Fake "success" from the browser | Medium | High | Server confirms with the provider | Forged callback |
| T3 | Fake webhook | Medium | High | Signature on raw body, no fallback secret | Wrong, missing and altered signatures |
| T4 | Replayed or reordered webhook | High (normal) | Medium | Unique event id; allowed transitions only | Same event 10 times; failed after captured |
| T5 | Price changed in the browser | Medium | High | Price only from the server; compare amount and currency | Altered amount |
| T6 | A payment reused for another team | Medium | High | Order bound to payer, meet and team; unique payment id | Present a payment to another order |
| T7 | Double charge from double click or two tabs | High | Medium | One open order per team and purpose | 50 requests at once |
| T8 | One coach reads another's payment | Medium | High | Owner check on every read | Swap ids |
| T9 | Refund fraud by staff or a stolen account | Low | High | Two people, limits, recent password, alert | Self-approval refused |
| T10 | Refund sent twice after a crash | Medium | High | Save the refund and its key before calling; reuse the key | Kill the app mid-refund |
| T11 | Leaked provider key | Low | High | Vault, rotation, alerts | Secret scan; start-up check |
| T12 | Injected script on the payment page | Low | High | Strict content policy; provider-hosted cards | Policy test in CI |
| T13 | Payment details in logs | Medium | Medium | Allow-list of loggable fields | Scan logs after a full run |
| T14 | Flood of webhooks or orders | Medium | Medium | Limits, small fast handler | Load test |
| T15 | Someone edits payment history | Low | High | Insert-only events; backups the app cannot delete | No update path in code |
| T16 | Sandbox used in production | Low | High | Start-up refusal; "TEST" label | Start with the wrong setting |
| T17 | Failover during a payment | Low | Medium | Majority writes; leases expire; recovery job | Drill |
| T18 | Phishing copy of our checkout | Medium | High | One known domain; the UPI app shows the payee's name | – |

**Accepted for now:** the provider's own outage or breach; a customer approving a payment they later
dispute; database administrators can alter history (backups allow detection, not prevention).
