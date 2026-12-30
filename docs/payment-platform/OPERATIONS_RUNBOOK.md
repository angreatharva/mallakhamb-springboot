# Operations runbook (draft)

PayCore does not exist yet. Sections marked **today** work with the current system; the rest is to be
tested and completed during the build.

## "I paid but my team is not submitted" (today)

1. Ask for the payment id (`pay_…`) or the UPI reference. Never ask for a PIN, OTP or card number.
2. In the Razorpay dashboard, open the payment. Note status, amount, and the order's notes (meet, team, coach).
3. Search the payment id in Admin → Transactions.

| Razorpay says | Our app says | Do |
|---|---|---|
| Captured | Needs Review | Read the reason. Fix the entry, or refund in Razorpay if it is a second payment |
| Captured | Nothing | F1 if the December fixes are not deployed, otherwise possibly F7. Do **not** ask for a second payment. A Super Admin records the payment and submits the team in Fix → Entries |
| Captured | Failed or pending | Same (possibly F2) |
| Authorised | Anything | Check capture in Razorpay; uncaptured money returns after 3 days |
| Failed | Nothing | Wait for the automatic reversal; the customer may pay again |

4. Write the payment id in the reason field.

**Before each meet closes (today):** compare Razorpay's captured payments with Admin → Transactions.

## With PayCore

| Alert | First steps |
|---|---|
| Money without an entry | Open the order; apply it if the squad is right, otherwise ask for a refund |
| Webhook rejected | Compare the webhook secret with the provider's dashboard; replay after fixing |
| Webhook disabled by Razorpay | It happens after 24 h of failures. Enable it again; the recovery job covers the gap |
| Provider outage | Check its status page; tell coaches to wait, not to pay twice; do not switch provider for open orders |
| Settlement mismatch | Find the payment by id; explain fee, refund or timing; add a note |
| Refund failed | Check that the payment is under six months old; retry once; then contact the provider |

## Changing a secret

1. Create the new value at the provider, put it in Vault, restart the standby, then switch over.
2. For the webhook secret, expect failed deliveries between the two changes; Razorpay retries for 24 h.
3. Confirm one signed webhook, then remove the old value.
4. If a key leaked: replace it at once, then review refunds and API activity since the leak.

## Daily and monthly

Daily: "needs attention" is empty, mismatches are explained. Monthly: settlements match the bank statement;
who may approve refunds is still right.
