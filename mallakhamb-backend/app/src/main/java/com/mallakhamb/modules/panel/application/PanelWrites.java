package com.mallakhamb.modules.panel.application;

import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.MongoException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * Seating people on judging panels: judge-panel.service.js {@code saveJudges}, {@code createSingleJudge},
 * {@code updateJudge}, {@code deleteJudge} (a seat is vacated, never removed), and super-admin.service.js
 * {@code deleteJudge} (the seat removed). One person holds one seat per panel, except the Scorer and Time Keeper.
 */
@Service
public class PanelWrites {

    private static final String JUDGE = "Judge";
    private static final Pattern DUPLICATE = Pattern.compile("duplicate|E11000", Pattern.CASE_INSENSITIVE);
    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{24}");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;

    public PanelWrites(MongoTemplate mongo, MongooseCompat compat, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
    }

    /** Mongoose's cast of an {@code _id}: the CastError Node answers 400 INVALID_INPUT, {@code Invalid _id: <v>}. */
    static ObjectId castId(@Nullable Object id) {
        if (id instanceof ObjectId oid) {
            return oid;
        }
        if (id instanceof String s && OBJECT_ID.matcher(s).matches()) {
            return new ObjectId(s);
        }
        throw ApiException.of(ErrorCode.INVALID_INPUT, "Invalid _id: " + JsValues.string(id), Map.of());
    }

    private static List<?> types(@Nullable Object competitionTypes) {
        if (competitionTypes instanceof List<?> l) {
            return l;
        }
        return JsValues.truthy(competitionTypes) ? List.of(Objects.requireNonNull(competitionTypes)) : List.of();
    }

    private static boolean maySeatTogether(@Nullable Object a, @Nullable Object b) {
        return a instanceof String x
                && b instanceof String y
                && !x.equals(y)
                && JudgeSeat.SHAREABLE.stream().anyMatch(s -> s.wire().equals(x))
                && JudgeSeat.SHAREABLE.stream().anyMatch(s -> s.wire().equals(y));
    }

    private static @Nullable Object accountIdOf(Map<String, Object> data) {
        Object a = data.get("judgeAccount");
        return JsValues.truthy(a) ? a : data.get("judgeAccountId");
    }

    /** {@code assertAssignableJudgeAccount(id)}: the account exists and is not deactivated. */
    private void assertAssignable(Object judgeAccountId) {
        Document account = compat.findById(mongo.getDb(), "JudgeAccount", castId(judgeAccountId), null);
        if (account == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Judge account not found", Map.of());
        }
        if (Boolean.FALSE.equals(account.get("isActive"))) {
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, "That judge account is deactivated", Map.of());
        }
    }

    /** {@code assertNotAlreadyOnPanel(...)}: refuse a second seat for one person on one panel. */
    private void assertNotOnPanel(
            Object judgeAccountId,
            @Nullable Object competitionId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionTypes,
            @Nullable Object apparatus,
            @Nullable Object judgeType,
            @Nullable Object excludeJudgeId) {
        if (!JsValues.truthy(competitionId) || !JsValues.truthy(gender) || !JsValues.truthy(ageGroup)) {
            return;
        }
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("judgeAccount", judgeAccountId);
        query.put("competition", competitionId);
        query.put("gender", gender);
        query.put("ageGroup", ageGroup);
        List<?> types = types(competitionTypes);
        if (!types.isEmpty()) {
            query.put("competitionTypes", new Document("$in", types));
        }
        if (JsValues.truthy(apparatus)) {
            query.put("apparatus", new Document("$in", java.util.Arrays.asList(apparatus, null, "")));
        }
        String excluded = excludeJudgeId == null ? "" : JsValues.string(excludeJudgeId);
        for (Document row : compat.find(mongo.getDb(), JUDGE, query, "_id judgeType")) {
            if (!JsValues.string(row.get("_id")).equals(excluded)
                    && !maySeatTogether(row.get("judgeType"), judgeType)) {
                throw ApiException.of(
                        ErrorCode.BUSINESS_RULE_VIOLATION,
                        "That judge is already on this panel as " + JsValues.string(row.get("judgeType")),
                        Map.of());
            }
        }
    }

    /** The Judge model's pre-validate hook: a legacy Scorer on seat 7 is seat 6. */
    private static void scorerOnSix(Map<String, Object> doc) {
        if ("Scorer".equals(doc.get("judgeType")) && onSeven(doc.get("judgeNo"))) {
            doc.put("judgeNo", 6);
        }
    }

    /** {@code Number(judgeNo) === 7}. */
    private static boolean onSeven(@Nullable Object judgeNo) {
        return judgeNo != null && "7".equals(JsValues.string(judgeNo).strip());
    }

    private Map<String, Object> create(Map<String, Object> payload) {
        scorerOnSix(payload);
        return compat.toObject(JUDGE, compat.insertOne(mongo.getDb(), JUDGE, payload));
    }

    /** {@code createSingleJudge(judgeData, adminId)}. */
    public Map<String, Object> createOne(Map<String, Object> judgeData) {
        Object accountId = accountIdOf(judgeData);
        if (!JsValues.truthy(accountId)) {
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR, "A registered judge must be selected for this slot", Map.of());
        }
        assertAssignable(Objects.requireNonNull(accountId));
        assertNotOnPanel(
                accountId,
                judgeData.get("competition"),
                judgeData.get("gender"),
                judgeData.get("ageGroup"),
                judgeData.get("competitionTypes"),
                judgeData.get("apparatus"),
                judgeData.get("judgeType"),
                null);
        Map<String, Object> payload = new LinkedHashMap<>(judgeData);
        payload.put("judgeAccount", accountId);
        payload.put("isActive", true);
        payload.remove("judgeAccountId");
        return create(payload);
    }

    /** {@code updateJudge(judgeId, updates, adminId)}: a seat changes who sits in it. */
    public @Nullable Document update(Object judgeId, Map<String, Object> updates) {
        ObjectId id = castId(judgeId);
        Document judge = compat.findById(mongo.getDb(), JUDGE, id, null);
        if (judge == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Judge not found", Map.of());
        }
        Map<String, Object> payload = new LinkedHashMap<>(updates);
        payload.remove("name");
        payload.remove("username");
        payload.remove("password");
        payload.put("updatedAt", Date.from(clock.instant()));
        Object next = accountIdOf(updates);
        if (JsValues.truthy(next)) {
            assertAssignable(Objects.requireNonNull(next));
            assertNotOnPanel(
                    next,
                    judge.get("competition"),
                    judge.get("gender"),
                    judge.get("ageGroup"),
                    judge.get("competitionTypes"),
                    judge.get("apparatus"),
                    judge.get("judgeType"),
                    id);
            payload.put("judgeAccount", next);
            payload.put("isActive", true);
        }
        payload.remove("judgeAccountId");
        boolean remap = "Scorer".equals(judge.get("judgeType")) && onSeven(judge.get("judgeNo"));
        if (remap) {
            payload.put("judgeNo", 6);
        }
        try {
            return compat.findOneAndUpdate(
                    mongo.getDb(), JUDGE, new Document("_id", id), new Document("$set", payload));
        } catch (MongoException e) {
            // seat 6 may still hold a legacy Time Keeper: keep the Scorer where it is
            if (remap && DUPLICATE.matcher(String.valueOf(e.getMessage())).find()) {
                payload.remove("judgeNo");
                return compat.findOneAndUpdate(
                        mongo.getDb(), JUDGE, new Document("_id", id), new Document("$set", payload));
            }
            throw e;
        }
    }

    /** {@code deleteJudge(judgeId, adminId)}: the seat stays, holding nobody. */
    public void vacate(Object judgeId) {
        ObjectId id = castId(judgeId);
        if (compat.findById(mongo.getDb(), JUDGE, id, null) == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Judge not found", Map.of());
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("judgeAccount", null);
        set.put("isActive", false);
        compat.findOneAndUpdate(mongo.getDb(), JUDGE, new Document("_id", id), new Document("$set", set));
    }

    /** super-admin.service.js {@code deleteJudge(judgeId)}: {@code findByIdAndDelete}, found or not. */
    public void remove(Object judgeId) {
        mongo.getDb().getCollection("judgeassignments").deleteOne(new Document("_id", castId(judgeId)));
    }

    /** {@code saveJudges(competitionId, judges, adminId)}: each entry created, updated in its seat, or an error. */
    public Map<String, Object> saveAll(@Nullable Object competitionId, List<Map<String, Object>> judges) {
        List<Object> created = new ArrayList<>();
        List<Object> updated = new ArrayList<>();
        List<Object> errors = new ArrayList<>();
        for (Map<String, Object> judgeData : judges) {
            Object accountId = accountIdOf(judgeData);
            if (!JsValues.truthy(accountId)) {
                continue;
            }
            try {
                if (!(accountId instanceof String s && OBJECT_ID.matcher(s).matches())) {
                    throw new IllegalArgumentException(
                            "Cast to ObjectId failed for value \"" + JsValues.string(accountId)
                                    + "\" (type string) at path \"_id\" for model \"JudgeAccount\"");
                }
                assertAssignable(accountId);
                Document existing = null;
                if (JsValues.truthy(competitionId)
                        && JsValues.truthy(judgeData.get("gender"))
                        && JsValues.truthy(judgeData.get("ageGroup"))
                        && JsValues.truthy(judgeData.get("judgeNo"))) {
                    Map<String, Object> query = new LinkedHashMap<>();
                    query.put("competition", competitionId);
                    query.put("gender", judgeData.get("gender"));
                    query.put("ageGroup", judgeData.get("ageGroup"));
                    query.put("judgeNo", judgeData.get("judgeNo"));
                    List<?> types = types(judgeData.get("competitionTypes"));
                    if (!types.isEmpty()) {
                        query.put("competitionTypes", new Document("$in", types));
                    }
                    query.put(
                            "apparatus",
                            JsValues.truthy(judgeData.get("apparatus"))
                                    ? judgeData.get("apparatus")
                                    : new Document("$in", java.util.Arrays.asList(null, "")));
                    existing = compat.findOne(mongo.getDb(), JUDGE, query, null);
                }
                assertNotOnPanel(
                        accountId,
                        competitionId,
                        judgeData.get("gender"),
                        judgeData.get("ageGroup"),
                        judgeData.get("competitionTypes"),
                        judgeData.get("apparatus"),
                        judgeData.get("judgeType"),
                        existing == null ? null : existing.get("_id"));
                Map<String, Object> withStatus = new LinkedHashMap<>(judgeData);
                withStatus.put("judgeAccount", accountId);
                withStatus.put("competition", competitionId);
                withStatus.put("isActive", true);
                withStatus.remove("judgeAccountId");
                if (existing != null) {
                    LinkedHashSet<Object> merged = new LinkedHashSet<>(types(existing.get("competitionTypes")));
                    if (judgeData.get("competitionTypes") instanceof List<?> l) {
                        merged.addAll(l);
                    }
                    withStatus.put("competitionTypes", new ArrayList<>(merged));
                    updated.add(compat.findOneAndUpdate(
                            mongo.getDb(),
                            JUDGE,
                            new Document("_id", existing.get("_id")),
                            new Document("$set", withStatus)));
                } else {
                    created.add(create(withStatus));
                }
            } catch (RuntimeException e) {
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("judge", judgeData);
                error.put("error", messageOf(e));
                errors.add(error);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", created);
        out.put("updated", updated);
        out.put("errors", errors);
        return out;
    }

    /** {@code error.message}: a write error is the server's own text. */
    private static String messageOf(RuntimeException e) {
        if (e instanceof com.mongodb.MongoWriteException w) {
            return w.getError().getMessage();
        }
        if (e instanceof com.mongodb.MongoCommandException c) {
            return c.getErrorMessage();
        }
        return String.valueOf(e.getMessage());
    }
}
