package com.mallakhamb.modules.panel.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * Who sits on a meet's judging panels: judge-panel.service.js {@code getJudges} and {@code getAllJudgesSummary}, and
 * judge-account.repository.js {@code searchAssignable} (the registered judges an admin may seat).
 */
@Service
public class PanelReads {

    /** user-projection.util.js JUDGE_PUBLIC_FIELDS: never the account's password. */
    static final String JUDGE_PUBLIC_FIELDS =
            "_id judgeAccount competition competitionTypes gender ageGroup apparatus judgeNo judgeType isActive createdAt"
                    + " updatedAt";

    /** user-projection.util.js JUDGE_ACCOUNT_CARD_FIELDS (also judge-account.repository.js ASSIGNABLE_FIELDS). */
    static final String JUDGE_ACCOUNT_CARD_FIELDS = "_id firstName lastName email stateUnit certificationLevel";

    /** judge-assignment.util.js MINIMUM_PANEL_SEATS: the seats a category cannot be scored without. */
    static final List<String> MINIMUM_PANEL_SEATS =
            List.of("Senior Judge", "Judge 1", "Judge 2", "Scorer", "Time Keeper");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;

    public PanelReads(MongoTemplate mongo, MongooseCompat compat) {
        this.mongo = mongo;
        this.compat = compat;
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    /** user-projection.util.js {@code fullName(doc)}: the stored halves, joined. */
    static String fullName(@Nullable Object doc) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            Object v = JsValues.get(doc, k);
            if (JsValues.truthy(v)) {
                parts.add(JsValues.string(v));
            }
        }
        return String.join(" ", parts).strip();
    }

    /** user-projection.util.js {@code flattenJudgeAccount(judge)}: the populated account's name and email on the seat. */
    static Map<String, Object> flatten(Document judge) {
        Map<String, Object> out = new LinkedHashMap<>(judge);
        if (!(judge.get("judgeAccount") instanceof Map<?, ?> account)) {
            out.put("name", "");
            out.put("email", null);
            return out;
        }
        out.put("judgeAccount", account.get("_id"));
        out.put("account", account);
        out.put("firstName", JsValues.truthy(account.get("firstName")) ? account.get("firstName") : "");
        out.put("lastName", JsValues.truthy(account.get("lastName")) ? account.get("lastName") : "");
        out.put("name", fullName(account));
        out.put("email", JsValues.truthy(account.get("email")) ? account.get("email") : null);
        return out;
    }

    /**
     * {@code getJudges(competitionId, { gender, ageGroup, competitionTypes, apparatus })}: the live seats, newest
     * first, each with its judge's card. A seat with no apparatus judges every apparatus in its category.
     */
    public List<Map<String, Object>> judges(@Nullable Object competitionId, Map<String, Object> filters) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("competition", competitionId);
        query.put("isActive", true);
        for (String k : List.of("gender", "ageGroup")) {
            if (JsValues.truthy(filters.get(k))) {
                query.put(k, filters.get(k));
            }
        }
        Object types = filters.get("competitionTypes");
        if (JsValues.truthy(types)) {
            query.put("competitionTypes", Map.of("$in", types instanceof List<?> l ? l : List.of(types)));
        }
        Object apparatus = filters.get("apparatus");
        if (JsValues.truthy(apparatus)) {
            List<@Nullable Object> any = new ArrayList<>();
            any.add(apparatus);
            any.add(null);
            any.add("");
            query.put("apparatus", Map.of("$in", any));
        }
        List<Document> seats = compat.find(
                mongo.getDb(),
                "Judge",
                compat.notDeleted("Judge", query),
                JUDGE_PUBLIC_FIELDS,
                new Document("createdAt", -1),
                0,
                0);
        compat.populate(mongo.getDb(), "Judge", seats, "judgeAccount", JUDGE_ACCOUNT_CARD_FIELDS);
        return seats.stream().map(PanelReads::flatten).toList();
    }

    /** {@code searchAssignable(query)}: active judges whose first or last name or email starts a word with the query. */
    public List<Map<String, Object>> searchAccounts(@Nullable Object q) {
        String term = (JsValues.truthy(q) ? JsValues.string(q) : "").strip();
        if (term.length() < 2) {
            return List.of();
        }
        Document pattern = new Document("$regex", "(^|\\s)" + escape(term)).append("$options", "i");
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("isActive", true);
        filter.put("$or", List.of(Map.of("firstName", pattern), Map.of("lastName", pattern), Map.of("email", pattern)));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document account : compat.find(
                mongo.getDb(),
                "JudgeAccount",
                compat.notDeleted("JudgeAccount", filter),
                JUDGE_ACCOUNT_CARD_FIELDS,
                new Document("lastName", 1).append("firstName", 1),
                0,
                20)) {
            Map<String, Object> row = new LinkedHashMap<>(account);
            row.put("name", fullName(account));
            out.add(row);
        }
        return out;
    }

    private static final Pattern REGEX_SPECIAL = Pattern.compile("[.*+?^${}()|\\[\\]\\\\]");

    /** {@code term.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}. */
    private static String escape(String term) {
        return REGEX_SPECIAL.matcher(term).replaceAll("\\\\$0");
    }

    private static Map<String, Object> typeBucket(List<String> apparatus) {
        Map<String, Object> byApparatus = new LinkedHashMap<>();
        apparatus.forEach(a -> byApparatus.put(a, bucket()));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("judges", new ArrayList<>());
        m.put("byApparatus", byApparatus);
        m.put("hasMinimumJudges", false);
        m.put("isStarted", false);
        return m;
    }

    private static Map<String, Object> bucket() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("judges", new ArrayList<>());
        return m;
    }

    private static Map<String, Object> category(@Nullable Object gender, @Nullable Object ageGroup) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("gender", gender);
        m.put("ageGroup", ageGroup);
        m.put("competitionTypes", new LinkedHashMap<String, Object>());
        return m;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(@Nullable Object v) {
        return (Map<String, Object>) java.util.Objects.requireNonNull(v);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> judgesOf(Object bucket) {
        return (List<Object>) java.util.Objects.requireNonNull(map(bucket).get("judges"));
    }

    private static boolean minimallyStaffed(List<Object> judges) {
        return MINIMUM_PANEL_SEATS.stream()
                .allMatch(type -> judges.stream().anyMatch(j -> type.equals(JsValues.get(j, "judgeType"))));
    }

    /**
     * {@code getAllJudgesSummary(competitionId)}: per category and competition type, the filled seats, the seats each
     * apparatus the meet runs has (a seat with no apparatus counts for all), whether each has the minimum panel, and
     * whether the category has started.
     */
    public Map<String, Object> summary(@Nullable Object competitionId) {
        Document competition = competitionId == null
                ? null
                : compat.findOne(
                        mongo.getDb(),
                        "Competition",
                        compat.notDeleted("Competition", Map.of("_id", competitionId)),
                        null);
        Map<String, Object> out = new LinkedHashMap<>();
        if (competition == null) {
            out.put("summary", List.of());
            out.put("totalJudges", 0);
            out.put("activeJudges", 0);
            out.put("byCompetition", Map.of());
            return out;
        }
        Object compId = competitionId;
        Map<String, Object> filled = new LinkedHashMap<>();
        filled.put("competition", compId);
        filled.put("judgeAccount", new Document("$ne", null));
        long totalJudges = compat.count(mongo.getDb(), "Judge", compat.notDeleted("Judge", filled));
        Map<String, Object> active = new LinkedHashMap<>(filled);
        active.put("isActive", true);
        long activeJudges = compat.count(mongo.getDb(), "Judge", compat.notDeleted("Judge", active));
        List<Document> seats = compat.find(
                mongo.getDb(),
                "Judge",
                compat.notDeleted("Judge", Map.of("competition", compId)),
                "judgeAccount gender ageGroup competitionTypes apparatus judgeType judgeNo isActive");
        compat.populate(mongo.getDb(), "Judge", seats, "judgeAccount", JUDGE_ACCOUNT_CARD_FIELDS);
        Object config = competition.get("apparatusConfig");
        java.util.function.Function<Object, List<String>> apparatusForType = type -> {
            List<String> names = new ArrayList<>();
            for (Object a : list(JsValues.get(config, JsValues.string(type)))) {
                if (JsValues.truthy(a)) {
                    names.add(JsValues.string(a));
                }
            }
            return names;
        };
        long seatCount =
                compat.count(mongo.getDb(), "Judge", compat.notDeleted("Judge", Map.of("competition", compId)));
        Map<String, Object> byCompetition = new LinkedHashMap<>();
        byCompetition.put(JsValues.string(compId), seatCount);

        Map<String, Map<String, Object>> summary = new LinkedHashMap<>();
        List<Object> categories = new ArrayList<>(list(competition.get("ageGroups")));
        Set<Object> genders = new LinkedHashSet<>();
        categories.forEach(ag -> genders.add(JsValues.get(ag, "gender")));
        for (Object gender : genders) {
            if (Eligibility.categoryAgeGroups(competition, gender).contains(Eligibility.ALL_AGES)) {
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("gender", gender);
                extra.put("ageGroup", Eligibility.ALL_AGES);
                categories.add(extra);
            }
        }
        List<?> meetTypes = list(competition.get("competitionTypes"));
        for (Object ag : categories) {
            Object gender = JsValues.get(ag, "gender");
            Object ageGroup = JsValues.get(ag, "ageGroup");
            Map<String, Object> entry = category(gender, ageGroup);
            summary.put(JsValues.string(gender) + "_" + JsValues.string(ageGroup), entry);
            for (Object ct : meetTypes) {
                map(entry.get("competitionTypes")).put(JsValues.string(ct), typeBucket(apparatusForType.apply(ct)));
            }
        }
        for (Document judge : seats) {
            Map<String, Object> flat = flatten(judge);
            Object gender = flat.get("gender");
            Object ageGroup = flat.get("ageGroup");
            if (!JsValues.truthy(gender) || !JsValues.truthy(ageGroup) || !JsValues.truthy(flat.get("judgeAccount"))) {
                continue;
            }
            Map<String, Object> entry = summary.computeIfAbsent(
                    JsValues.string(gender) + "_" + JsValues.string(ageGroup), k -> category(gender, ageGroup));
            Map<String, Object> types = map(entry.get("competitionTypes"));
            for (Object ct : list(flat.get("competitionTypes"))) {
                Map<String, Object> type =
                        map(types.computeIfAbsent(JsValues.string(ct), k -> typeBucket(apparatusForType.apply(ct))));
                Map<String, Object> seat = new LinkedHashMap<>();
                seat.put("_id", flat.get("_id"));
                seat.put("name", flat.get("name"));
                seat.put("email", flat.get("email"));
                seat.put("judgeType", flat.get("judgeType"));
                if (flat.containsKey("judgeNo")) {
                    seat.put("judgeNo", flat.get("judgeNo"));
                }
                seat.put("apparatus", JsValues.truthy(flat.get("apparatus")) ? flat.get("apparatus") : null);
                judgesOf(type).add(seat);
                Map<String, Object> buckets = map(type.get("byApparatus"));
                List<String> covers = JsValues.truthy(flat.get("apparatus"))
                        ? List.of(JsValues.string(flat.get("apparatus")))
                        : new ArrayList<>(buckets.keySet());
                for (String a : covers) {
                    judgesOf(buckets.computeIfAbsent(a, k -> bucket())).add(seat);
                }
            }
        }
        for (Object started : list(competition.get("startedAgeGroups"))) {
            Map<String, Object> entry = summary.get(JsValues.string(JsValues.get(started, "gender")) + "_"
                    + JsValues.string(JsValues.get(started, "ageGroup")));
            if (entry != null) {
                Object type = map(entry.get("competitionTypes"))
                        .get(JsValues.string(JsValues.get(started, "competitionType")));
                if (type != null) {
                    map(type).put("isStarted", true);
                }
            }
        }
        for (Map<String, Object> entry : summary.values()) {
            for (Object t : map(entry.get("competitionTypes")).values()) {
                Map<String, Object> type = map(t);
                Map<String, Object> buckets = map(type.get("byApparatus"));
                boolean all = true;
                for (Object b : buckets.values()) {
                    boolean ok = minimallyStaffed(judgesOf(b));
                    map(b).put("hasMinimumJudges", ok);
                    all &= ok;
                }
                type.put("hasMinimumJudges", buckets.isEmpty() ? minimallyStaffed(judgesOf(type)) : all);
            }
        }
        out.put("summary", new ArrayList<>(summary.values()));
        out.put("totalJudges", totalJudges);
        out.put("activeJudges", activeJudges);
        out.put("byCompetition", byCompetition);
        return out;
    }
}
