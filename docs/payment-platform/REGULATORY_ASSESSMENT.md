# Regulatory assessment

**This is research, not legal advice.** RBI consolidated several rules in November and December 2026.
Have a payments lawyer confirm this page before launch.

## Short answer

- We may build our own checkout, records, webhooks, dashboard and refund requests **as a merchant**.
- We may not collect customers' money and pass it on to other merchants as a business without RBI authorisation.
- Our money must go from the customer, through an authorised PA or bank, straight to the merchant's account.

## Rules checked

| Rule | What it says | Effect on us |
|---|---|---|
| [RBI Payment Aggregator Directions](https://www.rbi.org.in/Scripts/BS_ViewMasDirections.aspx?id=12896), 15 Sep 2025, updated 11 Nov 2026 [V] | A non-bank PA needs authorisation, ₹15 crore net worth on applying and ₹25 crore by the end of the third financial year, escrow, merchant KYC, dispute handling | We stay a merchant. A technology-only gateway that never handles funds is outside the authorisation rules, and is encouraged to follow the security annex |
| Same, on merchants [V] | The PA must check merchants' security and PCI status; card credentials must not be stored where a merchant can reach them; refunds go to the original method | Expect a security questionnaire; never store cards |
| Payment and Settlement Systems Act, 2007 [A] | The law behind the authorisation requirement; the Act was not read | Lawyer to confirm |
| [Operational Governance Directions](https://taxguru.in/rbi/reserve-bank-india-payment-systems-operational-governance-directions-2026-2.html), 24 Dec 2026 [S] | Replace the 2018 data-storage circular; system providers keep payment data in India | Aimed at providers. The main system is in Mumbai; **confirm the Atlas backup region** |
| [Customer Protection Directions](https://taxguru.in/rbi/rbi-digital-payments-customer-protection-directions-2026.html), 24 Dec 2026 [S] | Failed UPI merchant payments reversed by T+5, then ₹100 a day; aimed at providers and participants | Tell customers the timeline. Do not refund by hand while an automatic reversal is possible |
| [Card-based Transaction Directions](https://taxguru.in/rbi/rbi-digital-payments-card-based-transaction-directions-2026-card-security-tokenisation-mdr.html), 27 Nov 2026 [S] | Only issuers and networks may store card data; others may keep last four digits and issuer name | No saved cards |
| [Authentication Directions](https://taxguru.in/rbi/rbi-issues-rules-digital-payment-authentication.html), in force 1 Apr 2026 [S] | Two factors for domestic digital payments, with exemptions | Done by the bank and provider. We never see OTP or PIN |
| UPI collect withdrawal, 28 Feb 2026 [V, [Razorpay](https://razorpay.com/docs/payments/payment-gateway/web-integration/custom/)] | Typing a UPI ID to pay is withdrawn, with exceptions; sources disagree on iOS | Offer QR and UPI app only |
| UPI merchant charge of 0.4% above ₹2,000 [S] | Announced, then deferred; no date in the Dec 2026 reports found | Watch; merchants may not pass it to payers |
| DPDP Act and Rules [S, [summary](https://dpdpact.info/guides/dpdp-rules-2025-explained.html)] | Main duties from about 13 May 2027: notice, safeguards, breach notice to people without delay and full report within 72 hours, logs for one year, parental consent for children | Athletes include children. Payment records should hold ids, not athletes' details |

## Card data (PCI DSS)

- A merchant that **redirects** to the provider's page has the smallest scope. One that **embeds** the
  provider's form must also show its page is protected from script attacks, or get that confirmation from
  the provider ([PCI SSC FAQ 1588](https://www.pcisecuritystandards.org/faq/articles/Frequently_Asked_Question/how-does-an-e-commerce-merchant-meet-the-saq-a-eligibility-criteria-for-scripts/)) [V].
- The acquirer or PA decides which questionnaire applies. **Ask Razorpay which one it expects from us.**
- UPI payments involve no card data.

## Who is responsible

**A** = we can do it as a merchant. **B** = the authorised provider or bank does it. **C** = needs RBI
authorisation. **D** = needs certification, contract or assessment.

| Function | Class |
|---|---|
| Checkout page, order records, status display | A |
| Webhook receipt, reconciliation, dashboards, audit trail | A |
| Asking for a refund by API | A (the money moves through B) |
| Choosing between contracted providers | A |
| Processing UPI, cards, net banking; two-factor checks | B |
| Escrow, settlement, chargebacks | B |
| Saving cards as tokens | B |
| Collecting for other merchants and paying them | **C**, or use the provider's split product |
| Holding balances or a wallet | **C** |
| Our own card entry form | **D** full PCI DSS |
| Embedded provider form | **D** PCI self-assessment |
| Direct UPI through a sponsor bank | **D** bank and NPCI approval [A] |
| Offering PayCore to other organisations | **D** at least; **C** if funds touch us |

## The open question that can change the design

`/host-competition` lets **other organisations** run meets here, and entry fees go through one Razorpay
account. The repository does not say who owns that money.

| If | Then |
|---|---|
| We run every meet and keep the fees | Ordinary merchant. The plan stands |
| Organisers are owed the fees | We may be acting as a marketplace. The Directions let a PA serve a marketplace only for sellers onboarded on it, and limit payments to third parties [V]. Use the provider's split product, onboard organisers with KYC, and get a legal opinion **before** launch |

## Before going live

- [ ] Legal opinion on organisers' money, and on this page
- [ ] Razorpay's written answer on PCI questionnaire and QR use
- [ ] Privacy, terms and refund pages (none were found in the app)
- [ ] Backup region confirmed
- [ ] Independent security review with findings closed

Until all are done, PayCore must not be called production-ready or compliant.
