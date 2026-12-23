package com.mallakhamb.engines.fees;

import static com.mallakhamb.engines.testing.EngineVectors.check;

import com.ibm.icu.text.Collator;
import com.ibm.icu.util.ULocale;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** The fee engine against every committed vector of {@code golden/cop-2022-11/fees}, at the vectors' fixed clock. */
class FeesGoldenTest {

    /** tools/node/golden/env.js FIXED_NOW. */
    private static final double NOW = Instant.parse("2026-11-24T06:30:00.000Z").toEpochMilli();

    @Test
    void resolveFeeWindow() {
        check("fees", "resolveFeeWindow", c -> Fees.resolveFeeWindow(c.arg(0), c.arg(1), NOW));
    }

    @Test
    void assertPaymentWindowOpen() {
        check("fees", "assertPaymentWindowOpen", c -> Fees.assertPaymentWindowOpen(c.arg(0), c.arg(1), NOW));
    }

    @Test
    void calculatePlayerFee() {
        check("fees", "calculatePlayerFee", c -> Fees.calculatePlayerFee(c.arg(0), c.arg(1)));
    }

    @Test
    void calculatePlayerAdditionAmount() {
        check(
                "fees",
                "calculatePlayerAdditionAmount",
                c -> Fees.calculatePlayerAdditionAmount(c.arg(0), c.arg(1), c.arg(2), NOW));
    }

    @Test
    void calculateTeamPaymentAmount() {
        check(
                "fees",
                "calculateTeamPaymentAmount",
                c -> Fees.calculateTeamPaymentAmount(c.arg(0), c.arg(1), c.arg(2), c.arg(3), NOW));
    }

    @Test
    void paidEntriesAfterPayment() {
        check(
                "fees",
                "paidEntriesAfterPayment",
                c -> Fees.paidEntriesAfterPayment(c.arg(0), c.arg(1), c.arg(2), c.arg(3), NOW));
    }

    @Test
    void ageGenderBreakdown() {
        Collator icu = Collator.getInstance(ULocale.ROOT);
        check("fees", "ageGenderBreakdown", c -> Fees.ageGenderBreakdown(c.arg(0), (a, b) -> icu.compare(a, b)));
    }

    @Test
    void applyDiscountCode() {
        check("fees", "applyDiscountCode", c -> Fees.applyDiscountCode(c.arg(0), c.arg(1), c.arg(2)));
    }
}
