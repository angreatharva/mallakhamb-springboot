# Payment rails plan: UPI, QR, cards, bank transfer

Planning only, 2026-12-29. Labels [V], [S], [A] are explained in the [README](README.md#documents).

## What "our gateway transfers the money" can mean

Our software shows the payment page, issues the QR or account number, confirms the payment and records it.
**The money itself moves from the customer's bank to our bank account through an authorised provider or our own
bank. It never sits with us.** Moving other people's money ourselves needs RBI authorisation
([REGULATORY_ASSESSMENT.md](REGULATORY_ASSESSMENT.md)).

This plan covers money coming **in**. Sending money **out** to organisers is a different product (split
settlement or payouts) and depends on question Q2 in the README.

## Recommendation

| Order | Rail | Through | Why |
|---|---|---|---|
| 1 | UPI app on phones, QR on desktop and at the desk | Razorpay | Suits most payers; possibly half today's fee |
| 2 | Cards and net banking | Razorpay's hosted checkout | Works today; card data stays off our servers |
| 3 | Bank transfer (NEFT, RTGS, IMPS) | Razorpay Smart Collect | Lowest listed fee on large payments |
| 4 | UPI and transfers straight into our bank | A bank collection API, ICICI first to ask | Could remove most fees, but needs a bank contract |

Build 1 to 3 on one provider. Start 4 only with a written bank quote.

## Compared

Cost is for one ₹5,000 payment at list price, with 18% GST on the fee.

| Rail | Rate | Cost | Confirmed by | Typical limit |
|---|---|---|---|---|
| Today: Razorpay standard | 2% [V] | ₹118.00 | Webhook | By method |
| UPI QR, Razorpay QR API | 0.99% [V] | ₹58.41 | Webhook | ₹1 lakh for ordinary UPI [S] |
| UPI app, card, net banking in hosted checkout | 2% [V] | ₹118.00 | Webhook | Card or bank limit |
| Bank transfer, Razorpay Smart Collect | 1% or ₹10, whichever is lower [V] | ₹11.80 | Webhook | IMPS ₹5 lakh; RTGS from ₹2 lakh; NEFT no RBI limit [S] |
| Bank transfer, Cashfree virtual account | ₹20 [V] | ₹23.60 | Webhook | Same |
| UPI straight to our bank, ICICI | No charge on bank-account UPI; RuPay credit is charged [V] | ₹0 + **unknown** API fees | Bank callback or status API | ₹1 lakh for ordinary UPI [S] |

Razorpay enables the QR API and Smart Collect on request. Smart Collect 2.0 also accepts UPI [V]. **If the ₹10 cap
covers UPI too, it beats the QR price on any payment above about ₹1,000. Ask Razorpay this first.**

## Rail 1: UPI and QR

1. The coach presses Pay. We save the order and its frozen price, then ask the provider for a QR.
2. Desktop and desk: show a **single-use, fixed-amount** QR with a countdown. Razorpay allows 2 minutes to 2 hours [V]; use 15 minutes.
3. Phone: open the UPI app through hosted checkout. Offer the QR as well, for paying from another phone.
4. The page says "waiting for payment" until **our server** has the provider's confirmation.
5. If the QR expires, make a new one on the same order.

Typing a UPI ID is not offered: that method was withdrawn on 28 Feb 2026, with exceptions.

### Why not draw the QR ourselves?

Anyone can make a `upi://pay` QR with our UPI ID and an amount, and it can take money. **But no source found shows
it telling our server that the money arrived.** That needs a provider or bank callback. So we will not:

- accept a customer's screenshot or typed UPI reference as proof;
- read bank SMS messages or scrape a bank website;
- collect entry fees on a personal UPI ID.

If online payment is down, the desk can take a payment into the organisation's own account. A Super Admin then checks the
**bank statement** and records it in Fix → Entries, as today.

## Rail 2: cards and net banking

- Use Razorpay's own checkout, opened with only the chosen method. `config.display` with `blocks`, `sequence` and `show_default_blocks: false` does this [V].
- We never see or store the card number, expiry, CVV or OTP. Records keep the method and, at most, the last four digits and issuer.
- No saved cards and no card form of our own: a server-to-server card integration needs PCI DSS certification.
- A full-page redirect has a smaller PCI scope than an embedded form. Ask Razorpay which assessment applies to us.

## Rail 3: bank transfer

1. The coach chooses "Bank transfer". We request a virtual account for **this order** and show its number, IFSC, the exact amount and the last date.
2. The coach pays from their own bank app. Nothing else is needed: the account number identifies the order.
3. The provider's `virtual_account.credited` webhook reaches us and the entry completes.

| What arrives | Result |
|---|---|
| Exact amount, in time | Entry completed |
| Too little or too much | `NEEDS_ATTENTION`: a person asks for a refund or agrees a correction. No automatic adding-up |
| After the last date | `NEEDS_ATTENTION` unless the entry and price are still valid |
| A second transfer | `NEEDS_ATTENTION`, refund suggested |
| Nothing | Order expires; nothing is charged |

- Offer it above a set amount (₹10,000 suggested) and **not on the last day of entries**: a transfer can arrive late.
- Orders stay open for 3 days, or until entries close or the late fee starts, whichever is first.
- The page read does not explain refunds, wrong amounts or closing the account. Confirm these before building.

## Rail 4: straight into our bank

ICICI lists APIs for UPI QR and app payments, callback, status and refund, and a "virtual identifier" for bank
transfers [V]. This removes the aggregator for UPI and transfers. Cards still need a provider.

| Gain | Price |
|---|---|
| No percentage fee on bank-account UPI | Onboarding, certification and support with a bank [A] |
| Money goes directly to our current account [V] | We build matching and refund handling per bank |
| | API eligibility and fees are not published: **quote needed** |

It becomes a second adapter, so the checkout and records do not change.

## One order, any rail

- The customer may change method on the same order. We close the old QR or account first; if money still arrives there, it is recorded as a late payment.
- Matching uses **our stored reference** for the QR, account or provider order, never the payer's name or amount alone.
- Only a signed webhook or our own status request confirms a payment. Webhook, page and recovery job use the same completion code.
- Refunds go back through the provider that took the payment.

## Design changes needed

| Document | Change |
|---|---|
| [API_SPECIFICATION.md](API_SPECIFICATION.md) | `method` is `upi`, `card`, `netbanking` or `bank_transfer`; new `bank_transfer` action; provider calls to open and close a collection |
| [DATABASE_DESIGN.md](DATABASE_DESIGN.md) | An attempt stores the QR or account reference and the bank reference (UTR) |
| [PAYMENT_STATE_MACHINE.md](PAYMENT_STATE_MACHINE.md) | Wrong-amount and late-transfer cases |
| [TESTING_STRATEGY.md](TESTING_STRATEGY.md) | Scenarios 26–30 |

## Build order

My working time, rough. The waits decide the date.

| Step | Result | My time | Waits on |
|---|---|---|---|
| A | The three December payment commits copied here and ported to Java | 1–2 h | Your approval |
| B | Core and sandbox, with all rails simulated | 3–5 h | Q1, Q3 |
| C | UPI and QR, cards and net banking, checkout page | 4–7 h | QR API enabled; test keys |
| D | Bank transfer | 1–2 h | Smart Collect enabled |
| E | Refunds, reconciliation, dashboard | 2–3 h | Refund policy |
| F | Security review, then one small meet | 1–2 h of fixes | Outside reviewer; a real meet |
| G | Direct bank adapter, optional | 3–4 h | Bank contract |

If Razorpay does not enable the QR API, step C still ships with its hosted checkout at today's price.

## What you need to ask for

**Razorpay**

1. Please enable the QR Codes API and Smart Collect on our account. Is our business type eligible?
2. Does 0.99% apply to a QR shown on our own checkout page?
3. Does Smart Collect's "1% or ₹10" cover UPI as well as NEFT, RTGS and IMPS?
4. How are wrong amounts, late transfers and refunds handled on a virtual account?
5. Do both work in test mode, and which PCI questionnaire do you expect from us?

**ICICI, or the bank holding the organisation's current account**

1. Can we use the UPI QR, callback, status and refund APIs and virtual identifiers? What volume or company type is required?
2. What are the setup, monthly and per-payment charges, including RuPay credit on UPI?
3. How are callbacks signed, how long are they retried, and is there a test environment?

## Sources

- Razorpay: [pricing](https://razorpay.com/pricing/), [checkout method settings](https://razorpay.com/docs/payments/payment-gateway/web-integration/standard/configure-payment-methods/sample-code/)
- Cashfree: [UPI collect status](https://www.cashfree.com/docs/payments/manage/payment-methods/upi-collect)
- ICICI: [collection APIs](https://www.icici.bank.in/business-banking/cms/corporate-api-suite/collections-api), [UPI collections](https://www.icici.bank.in/business-banking/cms/merchant-solutions/upi-collections)
- UPI links: [2017 specification, third-party copy](https://www.labnol.org/files/linking.pdf) [S]
- Limits come from secondary sources that disagree on "per payment" or "per day". Recheck them before launch.
