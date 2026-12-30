# Provider comparison

Prices are list prices before 18% GST, checked 2026-12-29. Labels are explained in the [README](README.md#documents).

## Prices

| | Domestic cards, net banking | UPI | Fixed fees | Source |
|---|---|---|---|---|
| **Razorpay** | 2% (corporate cards 2.15%) | 2%; its QR product 0.99% | ₹0 | [V] [pricing](https://razorpay.com/pricing/) |
| **Cashfree** | 1.95% (corporate cards 2.25%) | 1.95% | None [S] | [V] [charges](https://www.cashfree.com/payment-gateway-charges/) |
| **PhonePe** | 1.99%, waived for new sign-ups for an unstated time | No separate rate published | ₹0 | [S] [review](https://paymentreview.com/reviews/phonepe-payment-gateway/) |
| **PayU** | 2% | On request | ₹0 | [S] [comparison](https://productgrowth.in/tools/compare/payu-vs-ccavenue/) |
| **CCAvenue** | 2% | Sources disagree | ₹1,200 a year, first year free | [S] same |
| **Stripe** | 2% | **Not for India-based accounts** [V] [UPI](https://docs.stripe.com/payments/upi) | – | [S] card price; new Indian businesses by invitation |

Cashfree gives new merchants 0% platform fee until 31 Mar 2027 or ₹20 lakh, whichever comes first; GST still applies [V].
All of these can negotiate at volume, so ask before comparing.

## Capabilities

| | Razorpay | Cashfree | PhonePe | PayU | CCAvenue | Stripe |
|---|---|---|---|---|---|---|
| Hosted checkout | Yes [V] | Yes [A] | Yes [V] | Yes [V] | [A] | Yes [V] |
| Webhook proof | HMAC of body [V] | HMAC of timestamp + body [V] | HMAC, or a hash of username:password [V] | SHA-512 of listed fields (partner docs) [V] | Not checked | Signature [V] |
| Webhook retries | 24 h, then disabled [V] | 3 by default, up to 10 [V] | Not checked | Not checked | Not checked | Not checked |
| Idempotent requests | Refunds; not found for orders [V] | `x-idempotency-key` on POST [V] | Our own refund id [V] | Token on refunds [V] | Not checked | [A] yes |
| Status lookup | Yes [V] | [A] | Yes [V] | Yes [V] | Not checked | Yes [A] |
| Refund API | Yes [V] | [A] | Yes [V] | Yes [V] | Not checked | Yes [V] |
| Settlement matching | Per payment with fee and tax [V] | Recon API [V] | Not checked | Settlement API [V] | Not checked | Not checked |
| Already integrated here | **Yes** | No | No | No | No | No |

Sources: Cashfree [webhooks](https://www.cashfree.com/docs/api-reference/payments/latest/webhooks/overview.md);
PhonePe [webhook](https://developer.phonepe.com/payment-gateway/website-integration/standard-checkout/api-integration/api-reference/webhook);
PayU [refunds](https://docs.payu.in/reference/refund_transaction_api).
PhonePe's username:password hash does not cover the message body, so with that mode always confirm by status lookup.

## Going direct to a bank

| | Payment aggregator | Bank gateway | UPI through a sponsor bank |
|---|---|---|---|
| Contract | Online sign-up and KYC | Bank relationship; price by negotiation [S, HDFC only] | Bank sponsorship and technical approval [A] |
| Methods | All, one integration | Often all, through the bank's gateway [S] | UPI only |
| Our work | Lowest | Similar, documentation varies [A] | Highest: certification, disputes, monitoring [A] |
| Price | Known | Unknown until quoted | Unknown until quoted |

**A direct bank link is not automatically cheaper.** ICICI Eazypay and SBIePay terms were not found.
Ask the bank that already holds the account for one written quote, and compare it with ₹2,360 per lakh.

## Where we can do better than a generic checkout

1. Show the entry fee breakdown on the payment page.
2. Put UPI first; the QR rate is the largest published saving.
3. Tell the coach "paid, still confirming" instead of "failed".
4. Match each settlement to a meet and team.

## Choice

**Stay with Razorpay for the first release.** The account, integration and history exist, and the
standard-rate gap to Cashfree is ₹59 per lakh. If a second provider is wanted, **Cashfree** is the best
candidate on what was found: body-signed webhooks, idempotent requests, a reconciliation API and a
time-limited offer. Stripe does not fit: no UPI for an Indian account.
