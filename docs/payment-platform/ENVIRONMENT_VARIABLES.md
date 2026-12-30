# Environment variables

Values never go in Git, documents, chat or the web app. Production values live in OCI Vault.

## Existing

| Name | Secret | Purpose |
|---|---|---|
| `RAZORPAY_KEY_ID` | No (sent to the browser) | Public key; `rzp_test_` or `rzp_live_` |
| `RAZORPAY_KEY_SECRET` | **Yes** | API calls, checkout signature |
| `RAZORPAY_WEBHOOK_SECRET` | **Yes** | Webhook signature; optional today, required by PayCore |
| `DISCOUNT_CODE_ENABLED` | No | 100% discount code on or off |
| `DISCOUNT_CODE` | **Yes** | The code |

## Proposed

| Name | Secret | Default | Purpose |
|---|---|---|---|
| `PAYCORE_ENABLED` | No | `false` | Master switch for new orders |
| `PAYCORE_PROVIDER` | No | `sandbox` | Default provider; a meet can override it |

Order lifetime, retry times and limits are constants in code until someone needs to change them.
A second provider adds its own key names at that time.

## The app refuses to start when

- `PAYCORE_ENABLED=true` and the webhook secret is missing;
- production uses the sandbox provider or a test key;
- any other environment uses a live key.

Nothing with a `VITE_` prefix may hold a secret: those values are built into the web app.
