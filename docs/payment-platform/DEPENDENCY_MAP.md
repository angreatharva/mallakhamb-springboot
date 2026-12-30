# Dependency map

```mermaid
flowchart TD
  Web[React app] --> API[Backend]
  Web -->|checkout.js, frames| RZ[Razorpay]
  API --> RZ
  RZ -->|webhooks| API
  API --> DB[(MongoDB replica set)]
  API --> OCR[OCR sidecar]
  API --> Mail[Gmail API]
  API --> Graf[Grafana Cloud]
  DB --> Obj[OCI Object Storage]
  DB --> Atlas[MongoDB Atlas copy]
  Vault[OCI Vault] --> API
```

## External services

| Service | Used for | If it is down |
|---|---|---|
| **Razorpay** | All online payments | No new payments; confirmations fail |
| MongoDB (self-hosted) | All data | No writes without 2 of 3 members |
| Gmail API | Email | Payment still works |
| OCI Vault | Secrets | Running app keeps working |
| Object Storage, Atlas | Backups | No effect on users |
| Grafana Cloud | Alerts | Blind, not broken |
| OCR sidecar | Paper forms | Manual typing |

## Payment libraries

| Where | Dependency |
|---|---|
| Node | `razorpay` 2.9 SDK, Node `crypto` |
| Java | None: JDK HTTP client and `javax.crypto` |
| Web | `https://checkout.razorpay.com/v1/checkout.js`, loaded when paying |

## Inside the application

| The payment module needs | From |
|---|---|
| Fees and windows | `:engines` `Fees` |
| Registration, squad, paid players | `registration`, `competitions` collection |
| Creating an athlete | `identity` |
| Walk-in drafts | `walkin` calls payment, not the reverse |
| Access rules, audit, metrics, config | `platform` |
