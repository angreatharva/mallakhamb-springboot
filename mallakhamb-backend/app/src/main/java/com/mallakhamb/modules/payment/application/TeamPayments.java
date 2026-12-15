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
 * coach.service.js's team payment (Pay Fees): a reopened team submitted again at no charge, and the discount code
 * quoted and redeemed. The walk-in desk calls these for the coach it serves, passing itself as {@code recordedBy}.
 */
@Service
public class TeamPayments {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final AppProperties properties;
    private final Clock clock;

    TeamPayments(MongoTemplate mongo, MongooseCompat compat, AppProperties properties, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.properties = properties;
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
        if (list(reg.get("paidEntries")).isEmpty()) {
            throw invalid("This team has not paid yet — use Pay Fees to submit it.");
        }
        List<?> players = list(reg.get("players"));
        if (players.isEmpty()) {
            throw invalid("Add at least one player before submitting the team.");
        }
        Date now = new Date(clock.millis());
        double amount = amount(l, new Js.JsDateValue(now.getTime()));
        if (amount != 0) {
            throw invalid("₹" + Js.string(amount)
                    + " is still due for the players added since the team was paid — use Pay Fees.");
        }
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("isSubmitted", true);
        fields.put("submittedAt", now);
        fields.put("paymentStatus", "completed");
        updateRegistration(l, fields);
        Document team = team(reg.get("team"));
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("resubmitted", true);
        metadata.put("playerCount", players.size());
        metadata.put("submittedAt", now);
        Object name = team == null ? null : team.get("name");
        transaction(
                l,
                coachId,
                null,
                "Team " + (JsValues.truthy(name) ? JsValues.string(name) : "(unnamed)")
                        + " submitted again after a reopen — every player already paid",
                metadata);
        out.put("amountPaid", 0);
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
    private static Object bson(@Nullable Object n) {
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
