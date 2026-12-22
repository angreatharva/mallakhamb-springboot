package com.mallakhamb.modules.payment.application;

import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsValidationError;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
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

    private record Loaded(Document competition, Map<?, ?> registration) {}

    /** {@code _loadRegistration(coachId, competitionId)}: the meet (not deleted) and this coach's registration. */
    private Loaded load(String coachId, String competitionId) {
        Document competition = compat.findOne(
                mongo.getDb(), "Competition", compat.notDeleted("Competition", Map.of("_id", competitionId)), null);
        if (competition == null) {
            throw notFound("Competition not found");
        }
        for (Object rt : list(competition.get("registeredTeams"))) {
            if (rt instanceof Map<?, ?> m && coachId.equals(JsValues.string(JsValues.or(m.get("coach"), "")))) {
                return new Loaded(competition, m);
            }
        }
        throw notFound("Team not registered for this competition");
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
            compat.insertOne(mongo.getDb(), "Transaction", tx);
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
        if (compat.findOne(
                                mongo.getDb(),
                                "Competition",
                                compat.notDeleted("Competition", Map.of("registeredTeams.paymentId", payment)),
                                null)
                        != null
                || compat.findOne(
                                mongo.getDb(),
                                "Transaction",
                                compat.notDeleted("Transaction", Map.of("metadata.razorpay_payment_id", payment)),
                                null)
                        != null) {
            throw invalid("Payment verification failed: this payment has already been used");
        }
        Document team = team(reg.get("team"));
        if (team == null) {
            throw notFound("Team not found");
        }
        double createdAt = Js.num(details.get("created_at"));
        Js.JsDateValue paidAt = new Js.JsDateValue(Double.isFinite(createdAt) ? createdAt * 1000 : clock.millis());
        int playerCount = owing(l);
        Map<String, Object> window = Fees.resolveFeeWindow(l.competition(), paidAt, clock.millis());
        double expected = amount(l, paidAt) * 100;
        Object paidAmount = details.get("amount");
        if (!(paidAmount instanceof Number n) || n.doubleValue() != expected) {
            throw invalid("Payment verification failed: Amount mismatch");
        }
        Date now = new Date(clock.millis());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("isSubmitted", true);
        fields.put("submittedAt", now);
        fields.put("paymentStatus", "completed");
        fields.put("paymentId", paymentId);
        fields.put("paymentOrderId", orderId);
        fields.put("paymentSignature", signature);
        fields.put("paymentVerifiedAt", now);
        fields.put("paymentAmount", bson(paidAmount));
        // Node also sets paymentMethod, but the registration schema has no such path, so Mongoose drops it
        fields.put("paidEntries", paidEntries(l, paidAt));
        updateRegistration(l, fields);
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
        metadata.put("submittedAt", now);
        metadata.put("verified", true);
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("source", "coach");
        tx.put("type", "team_submission");
        tx.put("amount", n.doubleValue() / 100);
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
        try {
            compat.insertOne(mongo.getDb(), "Transaction", tx);
        } catch (com.mongodb.MongoWriteException e) {
            // the webhook recorded this payment first (the unique index): keep its row, only add who took it
            if (e.getError().getCode() != 11000) {
                throw e;
            }
            if (recordedBy != null) {
                compat.updateMany(
                        mongo.getDb(),
                        "Transaction",
                        Map.of("metadata.razorpay_payment_id", payment),
                        Map.of("$set", Map.of("recordedBy", recordedBy)));
            }
        }
        out.put("payment", payload);
        return out;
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
        Object teamId = Objects.requireNonNull(l.registration().get("team"));
        Document set = new Document();
        fields.forEach((k, v) -> set.put("registeredTeams.$[registration]." + k, v));
        set.put("updatedAt", new Date(clock.millis()));
        mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        new Document("_id", l.competition().get("_id"))
                                .append("isDeleted", new Document("$ne", true))
                                .append("registeredTeams.team", teamId),
                        new Document("$set", set),
                        new com.mongodb.client.model.UpdateOptions()
                                .arrayFilters(List.of(new Document("registration.team", teamId))));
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
