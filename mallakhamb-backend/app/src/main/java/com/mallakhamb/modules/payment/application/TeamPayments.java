package com.mallakhamb.modules.payment.application;

import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsValidationError;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * coach.service.js's team payment (Pay Fees): the Razorpay order and its verification, a reopened team submitted
 * again at no charge, and the discount code quoted and redeemed. The walk-in desk calls these for the coach it serves, passing itself as {@code recordedBy}.
 */
@Service
public class TeamPayments {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final AppProperties properties;
    private final RazorpayGateway gateway;
    private final Clock clock;

    TeamPayments(
            MongoTemplate mongo,
            MongooseCompat compat,
            AppProperties properties,
            RazorpayGateway gateway,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.properties = properties;
        this.gateway = gateway;
        this.clock = clock;
    }

    record Loaded(Document competition, Map<?, ?> registration) {}

    /** {@code _loadRegistration(coachId, competitionId)}: the meet (not deleted) and this coach's registration. */
    private Loaded load(String coachId, String competitionId) {
        Document competition = compat.findOne(
                mongo.getDb(), "Competition", compat.notDeleted("Competition", Map.of("_id", competitionId)), null);
        if (competition == null) {
            throw notFound("Competition not found");
        }
        Map<?, ?> registration = registrationOf(competition, coachId);
        if (registration == null) {
            throw notFound("Team not registered for this competition");
        }
        return new Loaded(competition, registration);
    }

    private static @Nullable Map<?, ?> registrationOf(Document competition, String coachId) {
        for (Object rt : list(competition.get("registeredTeams"))) {
            if (rt instanceof Map<?, ?> m && coachId.equals(JsValues.string(JsValues.or(m.get("coach"), "")))) {
                return m;
            }
        }
        return null;
    }

    /** This coach's registration as it is now, or null. */
    private @Nullable Map<?, ?> registrationOf(String coachId, String competitionId) {
        Document competition = compat.findOne(
                mongo.getDb(), "Competition", compat.notDeleted("Competition", Map.of("_id", competitionId)), null);
        return competition == null ? null : registrationOf(competition, coachId);
    }

    /** {@code quoteTeamPaymentWithDiscount(coachId, competitionId, code)}: the price with the code, no side effects. */
    public Map<String, Object> quote(String coachId, String competitionId, @Nullable Object code) {
        Loaded l = load(coachId, competitionId);
        if (JsValues.truthy(l.registration().get("isSubmitted"))) {
            throw invalid("This team has already been submitted");
        }
        Map<String, Object> config = discountConfig();
        assertCodeValid(code, config);
        Js.JsDateValue at = new Js.JsDateValue(clock.millis());
        Map<String, Object> window = js(() -> Fees.assertPaymentWindowOpen(l.competition(), at, clock.millis()));
        double amount = amount(l, at);
        int owing = owing(l);
        if (amount == 0) {
            throw invalid(NOTHING_TO_PAY);
        }
        Map<String, Object> out = new LinkedHashMap<>(Fees.applyDiscountCode(amount, code, config));
        out.put("playerCount", owing);
        out.put("currency", "INR");
        Map<String, Object> fee = new LinkedHashMap<>();
        fee.put("phase", window.get("phase"));
        fee.put("isLate", window.get("isLate"));
        fee.put("lateFeePerPlayer", window.get("lateFeePerPlayer"));
        fee.put("lateFeeTotal", Js.num(window.get("lateFeePerPlayer")) * owing);
        out.put("fee", fee);
        return out;
    }

    /** {@code resubmitPaidTeam(coachId, competitionId)}: a reopened team whose players are all paid, locked again. */
    public Map<String, Object> resubmit(String coachId, String competitionId) {
        Loaded l = load(coachId, competitionId);
        Map<?, ?> reg = l.registration();
        Map<String, Object> out = result(coachId, competitionId);
        if (JsValues.truthy(reg.get("isSubmitted"))) {
            out.put("alreadySubmitted", true);
            out.put("amountPaid", 0);
            return out;
        }
        List<?> players = list(reg.get("players"));
        if (players.isEmpty()) {
            throw invalid("Add at least one player before submitting the team.");
        }
        Date now = new Date(clock.millis());
        Js.JsDateValue at = new Js.JsDateValue(now.getTime());
        // Never paid: only a free meet gets here, and it needs the registration window open.
        boolean freeEntry = list(reg.get("paidEntries")).isEmpty();
        if (freeEntry) {
            js(() -> Fees.assertPaymentWindowOpen(l.competition(), at, clock.millis()));
        }
        double amount = amount(l, at);
        if (amount != 0) {
            throw invalid(
                    freeEntry
                            ? "This team has not paid yet — use Pay Fees to submit it."
                            : "₹" + Js.string(amount)
                                    + " is still due for the players added since the team was paid — use Pay Fees.");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("isSubmitted", true);
        fields.put("submittedAt", now);
        fields.put("paymentStatus", "completed");
        fields.put("paidEntries", paidEntries(l, at)); // replacements move into the paid places they replaced
        updateRegistration(l, fields);
        Document team = team(reg.get("team"));
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("resubmitted", !freeEntry);
        metadata.put("freeEntry", freeEntry);
        metadata.put("playerCount", players.size());
        metadata.put("submittedAt", now);
        Object name = team == null ? null : team.get("name");
        transaction(
                l,
                coachId,
                null,
                "Team " + (JsValues.truthy(name) ? JsValues.string(name) : "(unnamed)")
                        + (freeEntry
                                ? " submitted — the meet charges no fee"
                                : " submitted again after a reopen — every player already paid"),
                metadata);
        out.put("amountPaid", 0);
        out.put("freeEntry", freeEntry);
        return out;
    }

    /** {@code redeemDiscountAndSubmit(coachId, competitionId, code, { recordedBy })}: a 100%-off entry, submitted. */
    public Map<String, Object> redeem(
            String coachId, String competitionId, @Nullable Object code, @Nullable String recordedBy) {
        if (compat.findOne(mongo.getDb(), "Coach", compat.notDeleted("Coach", Map.of("_id", coachId)), null) == null) {
            throw notFound("Coach not found");
        }
        Loaded l = load(coachId, competitionId);
        Map<?, ?> reg = l.registration();
        Map<String, Object> out = result(coachId, competitionId);
        if (JsValues.truthy(reg.get("isSubmitted"))) {
            out.put("alreadySubmitted", true);
            out.put("discountApplied", true);
            out.put("amountPaid", 0);
            return out;
        }
        Map<String, Object> config = discountConfig();
        assertCodeValid(code, config);
        Date now = new Date(clock.millis());
        Js.JsDateValue at = new Js.JsDateValue(now.getTime());
        js(() -> Fees.assertPaymentWindowOpen(l.competition(), at, clock.millis()));
        int playerCount = owing(l);
        double amount = amount(l, at);
        if (amount == 0) {
            throw invalid(NOTHING_TO_PAY);
        }
        Map<String, Object> discount = Fees.applyDiscountCode(amount, code, config);
        if (!Boolean.TRUE.equals(discount.get("applied")) || Js.num(discount.get("payableAmount")) != 0) {
            throw invalid("This discount code does not cover the full fee — pay through checkout instead");
        }
        Document team = team(reg.get("team"));
        if (team == null) {
            throw notFound("Team not found");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("isSubmitted", true);
        fields.put("submittedAt", now);
        fields.put("paymentStatus", "completed");
        fields.put("paymentAmount", 0);
        fields.put("paymentVerifiedAt", now);
        fields.put("paidEntries", paidEntries(l, at));
        updateRegistration(l, fields);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("discountApplied", true);
        metadata.put("discountPercent", bson(discount.get("percent")));
        metadata.put("originalAmount", bson(discount.get("originalAmount")));
        metadata.put("discountAmount", bson(discount.get("discountAmount")));
        metadata.put("playerCount", playerCount);
        metadata.put("submittedAt", now);
        transaction(
                l,
                coachId,
                recordedBy,
                "Team " + JsValues.string(team.get("name")) + " submitted with a " + Js.string(discount.get("percent"))
                        + "% discount code",
                metadata);
        out.put("discountApplied", true);
        out.put("discountPercent", discount.get("percent"));
        out.put("originalAmount", discount.get("originalAmount"));
        out.put("amountPaid", discount.get("payableAmount"));
        return out;
    }

    /** {@code createTeamPaymentOrder(coachId, competitionId, { recordedBy })}: the Razorpay order for what is owed. */
    public Map<String, Object> createOrder(String coachId, String competitionId, @Nullable String recordedBy) {
        if (compat.findOne(mongo.getDb(), "Coach", compat.notDeleted("Coach", Map.of("_id", coachId)), null) == null) {
            throw notFound("Coach not found");
        }
        Loaded l = load(coachId, competitionId);
        Document team = team(l.registration().get("team"));
        if (team == null) {
            throw notFound("Team not found");
        }
        Js.JsDateValue at = new Js.JsDateValue(clock.millis());
        Map<String, Object> window = js(() -> Fees.assertPaymentWindowOpen(l.competition(), at, clock.millis()));
        int playerCount = owing(l);
        double amount = amount(l, at);
        if (amount == 0) {
            throw invalid(NOTHING_TO_PAY);
        }
        double lateFeeTotal = Js.num(window.get("lateFeePerPlayer")) * playerCount;
        String teamId = JsValues.string(team.get("_id"));
        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("coachId", coachId);
        notes.put("competitionId", competitionId);
        notes.put("teamId", teamId);
        notes.put("teamName", team.get("name"));
        notes.put("playerCount", playerCount);
        notes.put("feePhase", window.get("phase"));
        notes.put("lateFeePerPlayer", bson(window.get("lateFeePerPlayer")));
        if (recordedBy != null) {
            notes.put("recordedBy", recordedBy);
            notes.put("channel", "walk-in-desk");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("currency", "INR");
        data.put("amount", bson(amount * 100));
        data.put("receipt", receipt(teamId));
        data.put("notes", notes);
        Map<String, Object> order;
        try {
            order = gateway.createOrder(data);
        } catch (RazorpayGateway.Refused e) {
            if (JsValues.truthy(e.description())) {
                throw invalid(JsValues.string(e.description()));
            }
            throw e;
        }
        // Before the coach can pay: this is how the webhook finds the entry if the browser never comes back.
        Map<String, Object> placed = new LinkedHashMap<>();
        placed.put("orderId", order.get("id"));
        if (recordedBy != null) {
            placed.put("recordedBy", recordedBy);
        }
        Document push = new Document(
                "registeredTeams.$[registration].paymentOrders",
                compat.castPushedEntry("Competition", "registeredTeams.paymentOrders", placed));
        if (!updateRegistration(l, new Document("$push", push), REGISTRATION_BY_TEAM)) {
            throw notFound("Team not registered for this competition");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", order.get("id"));
        o.put("amount", amount);
        o.put("currency", "INR");
        out.put("order", o);
        out.put("razorpayKeyId", properties.razorpay().keyId());
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("_id", team.get("_id"));
        t.put("name", team.get("name"));
        t.put("playerCount", playerCount);
        out.put("team", t);
        Map<String, Object> fee = new LinkedHashMap<>();
        fee.put("phase", window.get("phase"));
        fee.put("isLate", window.get("isLate"));
        fee.put("lateFeePerPlayer", window.get("lateFeePerPlayer"));
        fee.put("lateFeeTotal", lateFeeTotal);
        fee.put("dueBy", date(window.get("dueBy")));
        fee.put("closesAt", date(window.get("closesAt")));
        out.put("fee", fee);
        return out;
    }

    /** razorpay.gateway.js {@code buildReceipt(teamId)}: the team id's last 8 and the clock's last 8 digits. */
    String receipt(String teamId) {
        String now = Long.toString(clock.millis());
        return "rcpt_" + teamId.substring(Math.max(0, teamId.length() - 8)) + "_"
                + now.substring(Math.max(0, now.length() - 8));
    }

    /**
     * {@code verifyTeamPaymentAndSubmit(coachId, competitionId, payload, { recordedBy })}: the checkout's answer checked
     * with Razorpay (signature, status, order, the order's owner, not used before, the amount at the moment paid), then
     * the team submitted and the payment recorded.
     */
    public Map<String, Object> verify(
            String coachId, String competitionId, Map<String, Object> payload, @Nullable String recordedBy) {
        Object orderId = payload.get("razorpay_order_id");
        Object paymentId = payload.get("razorpay_payment_id");
        Object signature = payload.get("razorpay_signature");
        if (!JsValues.truthy(orderId) || !JsValues.truthy(paymentId) || !JsValues.truthy(signature)) {
            throw invalid("Missing required payment details");
        }
        Loaded l = load(coachId, competitionId);
        Map<?, ?> reg = l.registration();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("coachId", coachId);
        out.put("competitionId", competitionId);
        out.put("verified", true);
        out.put("submitted", true);
        if (JsValues.truthy(reg.get("isSubmitted"))) {
            out.put("alreadySubmitted", true);
            out.put("payment", payload);
            return out;
        }
        String order = JsValues.string(orderId);
        String payment = JsValues.string(paymentId);
        if (!gateway.signatureValid(order, payment, JsValues.string(signature))) {
            throw invalid("Payment verification failed: Invalid signature");
        }
        Map<String, Object> details = gateway.fetchPayment(payment);
        if (!List.of("captured", "authorized").contains(details.get("status"))) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("razorpay_order_id", orderId);
            metadata.put("razorpay_payment_id", paymentId);
            metadata.put("razorpay_status", details.get("status"));
            putDefined(metadata, details, "error_code");
            putDefined(metadata, details, "error_description");
            metadata.put("failedAt", new Date(clock.millis()));
            Map<String, Object> tx = new LinkedHashMap<>();
            tx.put("source", "coach");
            tx.put("type", "team_submission");
            tx.put("amount", Js.num(details.get("amount")) / 100);
            tx.put("competition", l.competition().get("_id"));
            tx.put("team", reg.get("team"));
            tx.put("coach", new ObjectId(coachId));
            tx.put("paymentStatus", "failed");
            tx.put("description", "Payment failed for team submission");
            tx.put("metadata", metadata);
            recordPayment(tx);
            throw invalid("Payment " + Js.string(details.get("status")) + ". Please try again or contact support.");
        }
        if (!order.equals(details.get("order_id"))) {
            throw invalid("Payment verification failed: Order mismatch");
        }
        Object notes = gateway.fetchOrder(order).get("notes");
        for (Map.Entry<String, String> e :
                Map.of("competitionId", competitionId, "coachId", coachId).entrySet()) {
            Object noted = notes instanceof Map<?, ?> m ? m.get(e.getKey()) : null;
            if (!(noted == null ? "" : JsValues.string(noted)).equals(e.getValue())) {
                throw invalid("Payment verification failed: this payment was made for a different registration");
            }
        }
        try {
            assertPaymentNotUsed(payment);
        } catch (RuntimeException e) {
            // The webhook may have completed this very entry since it was read above.
            Map<?, ?> latest = registrationOf(coachId, competitionId);
            if (latest != null
                    && JsValues.truthy(latest.get("isSubmitted"))
                    && Objects.equals(latest.get("paymentId"), paymentId)) {
                out.put("alreadySubmitted", true);
                out.put("payment", payload);
                return out;
            }
            throw e;
        }
        Document team = team(reg.get("team"));
        if (team == null) {
            throw notFound("Team not found");
        }
        details = gateway.ensureCaptured(details);
        // Node also sets paymentMethod, but the registration schema has no such path, so Mongoose drops it
        Completed done = completeTeamEntry(l, details, order, Map.of("paymentSignature", signature));
        int playerCount = done.playerCount();
        Map<String, Object> window = done.feeWindow();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("razorpay_order_id", orderId);
        metadata.put("razorpay_payment_id", paymentId);
        metadata.put("razorpay_signature", signature);
        metadata.put("razorpay_status", details.get("status"));
        metadata.put("payment_method", details.get("method"));
        metadata.put("playerCount", playerCount);
        metadata.put("feePhase", window.get("phase"));
        metadata.put("lateFeePerPlayer", bson(window.get("lateFeePerPlayer")));
        metadata.put("lateFeeTotal", bson(Js.num(window.get("lateFeePerPlayer")) * playerCount));
        metadata.put("submittedAt", new Date(clock.millis()));
        metadata.put("verified", true);
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("source", "coach");
        tx.put("type", "team_submission");
        tx.put("amount", Js.num(details.get("amount")) / 100);
        tx.put("competition", l.competition().get("_id"));
        tx.put("team", reg.get("team"));
        tx.put("coach", new ObjectId(coachId));
        if (recordedBy != null) {
            tx.put("recordedBy", new ObjectId(recordedBy));
        }
        tx.put("paymentStatus", "completed");
        tx.put(
                "description",
                "Team " + JsValues.string(team.get("name"))
                        + (recordedBy != null
                                ? " submitted at the walk-in desk"
                                : " submitted by coach for competition"));
        tx.put("metadata", metadata);
        recordPayment(tx);
        out.put("payment", payload);
        return out;
    }

    record Completed(int playerCount, Map<String, Object> feeWindow) {}

    /**
     * team-payment.js {@code completeTeamEntry}, for the coach's browser and the webhook, in either order: the amount
     * checked against what the squad owes at the moment Razorpay took the payment, then the entry paid and submitted.
     */
    Completed completeTeamEntry(Loaded l, Map<?, ?> payment, Object orderId, Map<String, Object> more) {
        Js.JsDateValue paidAt = paidAt(payment);
        Map<String, Object> window = Fees.resolveFeeWindow(l.competition(), paidAt, clock.millis());
        double expected = amount(l, paidAt) * 100;
        if (!(payment.get("amount") instanceof Number n) || n.doubleValue() != expected) {
            throw invalid(AMOUNT_MISMATCH);
        }
        Date now = new Date(clock.millis());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("isSubmitted", true);
        fields.put("submittedAt", now);
        fields.put("paymentStatus", "completed");
        fields.put("paymentGateway", "razorpay");
        if (payment.get("id") != null) {
            fields.put("paymentId", castString(payment.get("id")));
        }
        fields.put("paymentOrderId", castString(orderId));
        fields.put("paymentVerifiedAt", now);
        fields.put("paymentAmount", bson(n.doubleValue() / 100)); // rupees, like every stored amount
        fields.put("paidEntries", paidEntries(l, paidAt));
        fields.putAll(more);
        if (!submitPaid(l, fields)) {
            Document latest = meet(Objects.requireNonNull(l.competition().get("_id")));
            Map<?, ?> entry = latest == null
                    ? null
                    : registration(
                            latest, Objects.requireNonNull(l.registration().get("team")));
            // The other caller may have applied this same payment: that is success.
            if (entry == null || !Objects.equals(entry.get("paymentId"), payment.get("id"))) {
                throw invalid("Payment verification failed: the team "
                        + (entry == null ? "is no longer entered" : "was already submitted"));
            }
        }
        return new Completed(owing(l), window);
    }

    static final String AMOUNT_MISMATCH = "Payment verification failed: Amount mismatch";

    /** razorpay.gateway.js {@code paidAtFrom(payment)}: Razorpay's own {@code created_at}, else now. */
    Js.JsDateValue paidAt(Map<?, ?> payment) {
        double createdAt = Js.num(payment.get("created_at"));
        return new Js.JsDateValue(Double.isFinite(createdAt) ? createdAt * 1000 : clock.millis());
    }

    /**
     * razorpay.gateway.js {@code assertPaymentNotUsed}: on no registration and no completed transaction (a 'failed' row
     * paid for nothing: Razorpay can still capture that payment).
     */
    void assertPaymentNotUsed(String paymentId) {
        if (compat.findOne(
                                mongo.getDb(),
                                "Competition",
                                compat.notDeleted("Competition", Map.of("registeredTeams.paymentId", paymentId)),
                                null)
                        != null
                || recordedPayment(paymentId) != null) {
            throw invalid("Payment verification failed: this payment has already been used");
        }
    }

    /** The completed transaction this payment already has, if any. */
    @Nullable Document recordedPayment(@Nullable Object paymentId) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("metadata.razorpay_payment_id", paymentId);
        filter.put("paymentStatus", "completed");
        return compat.findOne(mongo.getDb(), "Transaction", compat.notDeleted("Transaction", filter), null);
    }

    /**
     * team-payment.js {@code recordPayment}: the payment's transaction, once per payment id (the unique index: 11000
     * means the other caller was first). A payment first reported failed and then captured: that row becomes the
     * completed one, and a completed row never goes back.
     */
    void recordPayment(Map<String, Object> tx) {
        try {
            compat.insertOne(mongo.getDb(), "Transaction", tx);
        } catch (com.mongodb.MongoWriteException e) {
            if (e.getError().getCode() != 11000) {
                throw e;
            }
            if ("completed".equals(tx.get("paymentStatus")) && tx.get("metadata") instanceof Map<?, ?> metadata) {
                compat.updateMany(
                        mongo.getDb(),
                        "Transaction",
                        Map.of(
                                "metadata.razorpay_payment_id",
                                Objects.requireNonNull(metadata.get("razorpay_payment_id")),
                                "paymentStatus",
                                Map.of("$ne", "completed")),
                        Map.of("$set", tx));
            }
        }
    }

    // ---- the webhook's half
    // ------------------------------------------------------------------------------------------

    /** {@code findOne({ 'registeredTeams.paymentOrders.orderId': orderId })} and the registration that placed it. */
    @Nullable Loaded byOrder(Object orderId) {
        Document competition = compat.findOne(
                mongo.getDb(),
                "Competition",
                compat.notDeleted("Competition", Map.of("registeredTeams.paymentOrders.orderId", orderId)),
                null);
        for (Object rt : competition == null ? List.of() : list(competition.get("registeredTeams"))) {
            if (rt instanceof Map<?, ?> m && order(m, orderId) != null) {
                return new Loaded(Objects.requireNonNull(competition), m);
            }
        }
        return null;
    }

    /** The registration's saved order with this id, compared strictly as Node does. */
    static @Nullable Map<?, ?> order(Map<?, ?> registration, Object orderId) {
        for (Object o : list(registration.get("paymentOrders"))) {
            if (o instanceof Map<?, ?> m && orderId.equals(m.get("orderId"))) {
                return m;
            }
        }
        return null;
    }

    /**
     * CompetitionRepository {@code markPaymentFailed}: not on an entry already paid. The condition is part of the
     * write, so a payment landing meanwhile still wins.
     */
    void markPaymentFailed(Loaded l) {
        updateRegistration(
                l,
                new Document("$set", new Document("registeredTeams.$[registration].paymentStatus", "failed")),
                new Document("registration.paymentStatus", new Document("$ne", "completed")));
    }

    /** Mongoose's String cast of a {@code trim: true} path: a string trimmed, a number or boolean as JS writes it. */
    private static Object castString(Object v) {
        if (v instanceof String s) {
            return JsStrings.trim(s);
        }
        return v instanceof Number || v instanceof Boolean ? JsValues.string(v) : v;
    }

    private static void putDefined(Map<String, Object> to, Map<String, Object> from, String key) {
        if (from.containsKey(key)) {
            to.put(key, from.get(key));
        }
    }

    static @Nullable Object date(@Nullable Object v) {
        return v instanceof Js.JsDateValue d ? new Date((long) d.time()) : v;
    }

    // ---- shared ----------------------------------------------------------------------------------------------------

    private static final String NOTHING_TO_PAY =
            "There is nothing to pay — every player is already paid for. Submit the team instead.";

    private static Map<String, Object> result(String coachId, String competitionId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("coachId", coachId);
        out.put("competitionId", competitionId);
        out.put("submitted", true);
        return out;
    }

    private double amount(Loaded l, Js.JsDateValue at) {
        Map<?, ?> reg = l.registration();
        return Fees.calculateTeamPaymentAmount(
                reg.get("players"), l.competition(), at, reg.get("paidEntries"), clock.millis());
    }

    private static int owing(Loaded l) {
        return Fees.unpaidPlayers(
                        l.registration().get("players"), l.registration().get("paidEntries"))
                .size();
    }

    private Map<String, Object> discountConfig() {
        AppProperties.Payments.Discount d = properties.payments().discount();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("enabled", d.enabled());
        config.put("code", d.code());
        return config;
    }

    /** payment.config.js {@code assertDiscountCodeValid}: one message for a wrong, blank or unset code. */
    private static void assertCodeValid(@Nullable Object code, Map<String, Object> config) {
        if (!Boolean.TRUE.equals(config.get("enabled"))) {
            throw invalid("Discount codes are not being accepted for this event");
        }
        if (!Fees.isDiscountCodeValid(code, config)) {
            throw invalid("That discount code is not valid");
        }
    }

    private @Nullable Document team(@Nullable Object teamId) {
        return teamId == null
                ? null
                : compat.findOne(mongo.getDb(), "Team", compat.notDeleted("Team", Map.of("_id", teamId)), null);
    }

    /** {@code paidEntriesAfterPayment(players, paidEntries, competition, at)}, cast as Mongoose stores it. */
    private List<Document> paidEntries(Loaded l, Js.JsDateValue at) {
        List<Document> out = new ArrayList<>();
        Map<?, ?> reg = l.registration();
        for (Object row : Fees.paidEntriesAfterPayment(
                reg.get("players"), reg.get("paidEntries"), l.competition(), at, clock.millis())) {
            Map<String, Object> e = new LinkedHashMap<>();
            ((Map<?, ?>) row)
                    .forEach((k, v) ->
                            e.put(String.valueOf(k), v instanceof Js.JsDateValue jd ? new Date((long) jd.time()) : v));
            out.add(compat.castPushedEntry("Competition", "registeredTeams.paidEntries", e));
        }
        return out;
    }

    /** CompetitionRepository {@code updateRegistrationFields}: {@code $set} on the registration found by team. */
    private void updateRegistration(Loaded l, Map<String, Object> fields) {
        Document set = new Document();
        fields.forEach((k, v) -> set.put("registeredTeams.$[registration]." + k, v));
        updateRegistration(l, new Document("$set", set), REGISTRATION_BY_TEAM);
    }

    /**
     * CompetitionRepository {@code submitPaidRegistration}: as {@link #updateRegistration}, unless the entry is
     * submitted already. The condition is part of the write, so two payments landing together do not both count.
     */
    private boolean submitPaid(Loaded l, Map<String, Object> fields) {
        Object teamId = Objects.requireNonNull(l.registration().get("team"));
        Document notSubmitted = new Document("$ne", true);
        Document set = new Document();
        fields.forEach((k, v) -> set.put("registeredTeams.$[registration]." + k, v));
        set.put("updatedAt", new Date(clock.millis()));
        return mongo.getDb()
                        .getCollection("competitions")
                        .updateOne(
                                new Document("_id", l.competition().get("_id"))
                                        .append("isDeleted", new Document("$ne", true))
                                        .append(
                                                "registeredTeams",
                                                new Document(
                                                        "$elemMatch",
                                                        new Document("team", teamId)
                                                                .append("isSubmitted", notSubmitted))),
                                new Document("$set", set),
                                new com.mongodb.client.model.UpdateOptions()
                                        .arrayFilters(List.of(new Document("registration.team", teamId)
                                                .append("registration.isSubmitted", notSubmitted))))
                        .getMatchedCount()
                > 0;
    }

    /** competitionRepository.findById(id): the live meet, or null. */
    @Nullable Document meet(Object id) {
        return compat.findOne(mongo.getDb(), "Competition", compat.notDeleted("Competition", Map.of("_id", id)), null);
    }

    private static @Nullable Map<?, ?> registration(Document competition, Object team) {
        for (Object rt : list(competition.get("registeredTeams"))) {
            if (rt instanceof Map<?, ?> m && team.equals(m.get("team"))) {
                return m;
            }
        }
        return null;
    }

    private static final Document REGISTRATION_BY_TEAM = new Document();

    /** {@code updateOne} on one registration, matched by its team and {@code condition}: false when there is none. */
    private boolean updateRegistration(Loaded l, Document update, Document condition) {
        Object teamId = Objects.requireNonNull(l.registration().get("team"));
        Document set = new Document(update.get("$set", new Document())).append("updatedAt", new Date(clock.millis()));
        Document filter = new Document("registration.team", teamId);
        filter.putAll(condition);
        return mongo.getDb()
                        .getCollection("competitions")
                        .updateOne(
                                new Document("_id", l.competition().get("_id"))
                                        .append("isDeleted", new Document("$ne", true))
                                        .append("registeredTeams.team", teamId),
                                new Document(update).append("$set", set),
                                new com.mongodb.client.model.UpdateOptions().arrayFilters(List.of(filter)))
                        .getMatchedCount()
                > 0;
    }

    /** {@code transactionRepository.create([...])}: a ₹0 team submission. */
    private void transaction(
            Loaded l, String coachId, @Nullable String recordedBy, String description, Map<String, Object> metadata) {
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("source", "coach");
        tx.put("type", "team_submission");
        tx.put("amount", 0);
        tx.put("competition", l.competition().get("_id"));
        tx.put("team", l.registration().get("team"));
        tx.put("coach", new ObjectId(coachId));
        if (recordedBy != null) {
            tx.put("recordedBy", new ObjectId(recordedBy));
        }
        tx.put("paymentStatus", "completed");
        tx.put("description", description);
        tx.put("metadata", metadata);
        compat.insertOne(mongo.getDb(), "Transaction", tx);
    }

    /** {@code metadata} is Mixed, so Mongoose leaves its numbers alone and js-bson writes an integral one as int32. */
    static Object bson(@Nullable Object n) {
        double d = Js.num(n);
        boolean int32 = d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE && !(d == 0 && 1 / d < 0);
        return int32 ? (Object) (int) d : d;
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static <T> T js(Supplier<T> call) {
        try {
            return call.get();
        } catch (JsValidationError e) {
            throw invalid(String.valueOf(e.getMessage()));
        }
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /** errors.js {@code NotFoundError(resource)}: the message is "<resource> not found", so these read "... not found not found". */
    private static ApiException notFound(String resource) {
        return ApiException.of(ErrorCode.NOT_FOUND, resource + " not found", Map.of());
    }
}
