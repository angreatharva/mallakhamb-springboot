# Deployment architecture

**No new server or service.** PayCore ships inside the existing Spring Boot application. The current
layout is described in [deploy/oci/ARCHITECTURE.md](../../deploy/oci/ARCHITECTURE.md).

| Need | Use | Note |
|---|---|---|
| Hosting | The two OCI app servers | One active, one standby |
| Database | The MongoDB replica set | New collections beside the old |
| Cache | None | Payment status is always read from the database |
| Queue | `payment_webhook_events` | Leases, retries, dead letters |
| Workers | A scheduled thread in the app | Runs only where the API runs; leases protect a failover |
| Logs | Existing journal | Ids and statuses only |
| Monitoring | Existing Grafana | Metrics and alerts below |
| Secrets | OCI Vault | See [ENVIRONMENT_VARIABLES.md](ENVIRONMENT_VARIABLES.md) |
| Backup | Existing: 15-minute slices, daily dump, Atlas hourly | See recovery |
| Deployment | Existing process | Database indexes are created before the feature is switched on |
| Scaling | A bigger server first | Leases already allow a second active server |

## Environments

| | Local | Test runs | Staging | Production |
|---|---|---|---|---|
| Provider | Sandbox | Sandbox, Razorpay stand-in | Razorpay **test** keys | Razorpay live keys |
| Database | Local | Throwaway | Staging | Production |
| Real money | Never | Never | Never | Only after your approval |

## Metrics and alerts

| Alert | When |
|---|---|
| Money without an entry | Any order in `NEEDS_ATTENTION` for 10 minutes |
| Webhook trouble | Any rejected signature, failed save or `DEAD` event |
| No webhooks | Captures found only by the recovery job, 3 in a row |
| Orders stuck | PROCESSING or AUTHORIZED longer than 30 minutes |
| Provider failing | Over 20% errors in 10 minutes, at least 10 calls |
| Success rate drop | Below the usual rate for that method; set after two meets |
| Refund | Each one by email; any failure as an alert |
| Reconciliation | Any mismatch, or the daily run missing |

## Recovery

- A server failure loses no acknowledged write (majority writes). Open orders are picked up by the job.
- A database restore can lose recent minutes. Afterwards, re-ask the provider about every order and payment
  since the restore point, before opening payments.
- Turning PayCore off for a meet stops **new** orders only. The webhook and recovery job keep running.
