package com.mallakhamb.modules.qualification.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.qualification.Qualification;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.modules.registration.application.SquadApparatus;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * qualification.service.js's recompute: {@code onCompetitionOneChange} (Competition I → the Competition III finals of
 * the category and the gender's Competition II final), {@code _store}, {@code _syncEntries} and {@code recomputeAll}.
 */
@Service
public class QualificationRecompute {

    private static final Logger log = LoggerFactory.getLogger(QualificationRecompute.class);
    private static final String MODEL = "Qualification";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final RulebookRegistry rulebooks;
    private final QualificationReads reads;
    private final Clock clock;

    public QualificationRecompute(
            MongoTemplate mongo,
            MongooseCompat compat,
            RulebookRegistry rulebooks,
            QualificationReads reads,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.rulebooks = rulebooks;
        this.reads = reads;
        this.clock = clock;
    }

    private static @Nullable String idOf(@Nullable Object value) {
        return QualificationReads.idOf(value);
    }

    private static List<?> listOf(@Nullable Object doc, String key) {
        return JsValues.get(doc, key) instanceof List<?> l ? l : List.of();
    }

    private static String shortApparatus(@Nullable Object a) {
        return JsValues.string(JsValues.truthy(a) ? a : "").replace(" Mallakhamb", "");
    }

    private static String groupLabel(@Nullable Object g, Map<?, ?> competition) {
        return Eligibility.ageGroupLabel(g, Eligibility.customAgeGroupsOf(competition));
    }

    private static List<?> types(Map<?, ?> competition) {
        return listOf(competition, "competitionTypes");
    }

    private Date now() {
        return Date.from(clock.instant());
    }

    private @Nullable Document competition(@Nullable Object id) {
        return compat.findOne(mongo.getDb(), "Competition", compat.notDeleted("Competition", mapOf("_id", id)), null);
    }

    private static Map<String, Object> mapOf(@Nullable Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put((String) Objects.requireNonNull(kv[i]), kv[i + 1]);
        }
        return out;
    }

    /** {@code recomputeAll(competitionId)}: every final of the meet, from scratch, then the list. */
    public List<Map<String, Object>> recomputeAll(Object competitionId) {
        onCompetitionOneChange(competitionId, null, null);
        return reads.list(competitionId);
    }

    /** {@code onCompetitionOneChange}: never throws; a failure is logged and the next change tries again. */
    public void onCompetitionOneChange(
            @Nullable Object competitionId, @Nullable Object gender, @Nullable Object ageGroup) {
        try {
            Document competition = competition(competitionId);
            if (!runsFinals(competition)) {
                return;
            }
            Document c = Objects.requireNonNull(competition);
            List<Object> genders = JsValues.truthy(gender) ? List.of(gender) : List.of("Male", "Female");
            for (Object g : genders) {
                List<Object> groups = JsValues.truthy(ageGroup) ? List.of(ageGroup) : ageGroups(c, g);
                for (Object group : groups) {
                    recomputeCategory(c, g, group);
                }
                if (types(c).contains("competition_2")) {
                    recomputeAllRound(c, g, ageGroup);
                }
                syncEntries(competitionId, g);
            }
        } catch (RuntimeException e) {
            log.error("Qualification recompute failed");
        }
    }

    /** {@code _runsFinals(competition)}. */
    private static boolean runsFinals(@Nullable Map<?, ?> competition) {
        if (competition == null || JsValues.truthy(competition.get("legacyFinals"))) {
            return false;
        }
        return types(competition).contains("competition_2")
                || types(competition).contains("competition_3");
    }

    /** {@code _ageGroups(competition, gender)}. */
    private static List<Object> ageGroups(Map<?, ?> competition, @Nullable Object gender) {
        List<Object> out = new ArrayList<>();
        for (Object g : listOf(competition, "ageGroups")) {
            if (Objects.equals(JsValues.get(g, "gender"), gender)) {
                out.add(JsValues.get(g, "ageGroup"));
            }
        }
        return out;
    }

    private List<String> offered(Map<?, ?> competition, String type, @Nullable Object gender) {
        @SuppressWarnings("unchecked")
        Map<String, ?> c = (Map<String, ?>) competition;
        return SquadApparatus.offered(rulebooks.current(), c, type, JsValues.string(gender));
    }

    /** team-visibility.util.js {@code isSubmittedRegistration}. */
    private static boolean submitted(@Nullable Object rt) {
        return rt != null
                && Boolean.TRUE.equals(JsValues.get(rt, "isSubmitted"))
                && !Boolean.FALSE.equals(JsValues.get(rt, "isActive"));
    }

    // ---- inputs

    private record Inputs(
            Map<String, List<Object>> rowsByApparatus,
            Map<String, Set<@Nullable String>> expected,
            Map<String, List<@Nullable String>> missing) {}

    /** {@code _categoryInputs}: the published Competition I rows by apparatus, who is entered, who has not locked. */
    private Inputs categoryInputs(Map<?, ?> competition, @Nullable Object gender, @Nullable Object ageGroup) {
        List<Document> docs = compat.find(
                mongo.getDb(),
                "Score",
                compat.notDeleted(
                        "Score",
                        mapOf(
                                "competition",
                                competition.get("_id"),
                                "gender",
                                gender,
                                "ageGroup",
                                ageGroup,
                                "competitionType",
                                "Competition I")),
                null);
        Map<String, List<Object>> rowsByApparatus = new LinkedHashMap<>();
        Map<String, Set<@Nullable String>> lockedTeams = new HashMap<>();
        List<String> offered = offered(competition, "competition_1", gender);
        for (Document doc : docs) {
            String team = idOf(doc.get("teamId"));
            boolean whole = JsValues.truthy(doc.get("isLocked"));
            Set<String> locked = new java.util.HashSet<>();
            for (Object a : listOf(doc, "lockedApparatus")) {
                locked.add(Ranking.apparatusKey(a));
            }
            for (Object row : published(doc)) {
                if (JsValues.truthy(JsValues.get(row, "isAbsent"))) {
                    continue;
                }
                Map<String, Object> r = new LinkedHashMap<>();
                ((Map<?, ?>) row).forEach((k, v) -> r.put(String.valueOf(k), v));
                r.put("teamId", team);
                rowsByApparatus
                        .computeIfAbsent(Ranking.apparatusKey(r.get("apparatus")), k -> new ArrayList<>())
                        .add(r);
            }
            for (String name : offered) {
                String key = Ranking.apparatusKey(name);
                if (whole || locked.contains(key)) {
                    lockedTeams.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(team);
                }
            }
        }
        Map<String, Set<@Nullable String>> expected = new LinkedHashMap<>();
        for (Object rt : listOf(competition, "registeredTeams")) {
            if (!submitted(rt)) {
                continue;
            }
            for (Object entry : listOf(rt, "players")) {
                if (!Objects.equals(JsValues.get(entry, "gender"), gender)
                        || !Objects.equals(JsValues.get(entry, "ageGroup"), ageGroup)) {
                    continue;
                }
                for (String name : Eligibility.apparatusList(JsValues.get(entry, "apparatus"), "competition_1")) {
                    expected.computeIfAbsent(Ranking.apparatusKey(name), k -> new LinkedHashSet<>())
                            .add(idOf(JsValues.get(rt, "team")));
                }
            }
        }
        Map<String, List<@Nullable String>> missing = new LinkedHashMap<>();
        expected.forEach((key, teams) -> {
            Set<@Nullable String> done = lockedTeams.getOrDefault(key, Set.of());
            List<@Nullable String> left = new ArrayList<>();
            for (String t : teams) {
                if (!done.contains(t)) {
                    left.add(t);
                }
            }
            missing.put(key, left);
        });
        return new Inputs(rowsByApparatus, expected, missing);
    }

    /** published-score.util.js {@code publishedPlayerScores(doc)}: Final-Submitted rows of a published apparatus. */
    private static List<Object> published(Document doc) {
        Set<String> locked = new java.util.HashSet<>();
        for (Object a : listOf(doc, "lockedApparatus")) {
            locked.add(Ranking.apparatusKey(a));
        }
        boolean whole = JsValues.truthy(doc.get("isLocked"));
        List<Object> rows = new ArrayList<>();
        for (Object ps : listOf(doc, "playerScores")) {
            if (ps instanceof Map<?, ?> m
                    && Boolean.TRUE.equals(m.get("isFinalized"))
                    && (whole
                            || Boolean.TRUE.equals(m.get("scorerLocked"))
                            || locked.contains(Ranking.apparatusKey(m.get("apparatus"))))) {
                rows.add(ps);
            }
        }
        return rows;
    }

    /** {@code _teamNames(ids)}: id → team (name, coach). */
    private Map<String, Document> teamNames(List<@Nullable String> ids) {
        Set<String> unique = new LinkedHashSet<>();
        for (String id : ids) {
            if (JsValues.truthy(id)) {
                unique.add(id);
            }
        }
        Map<String, Document> out = new HashMap<>();
        if (unique.isEmpty()) {
            return out;
        }
        Map<String, Object> filter = mapOf("_id", Map.of("$in", new ArrayList<>(unique)));
        for (Document t : compat.find(mongo.getDb(), "Team", compat.notDeleted("Team", filter), "name coach")) {
            out.put(JsValues.string(t.get("_id")), t);
        }
        return out;
    }

    private static @Nullable Object nameOf(Map<String, Document> names, @Nullable String id) {
        Document t = id == null ? null : names.get(id);
        Object name = t == null ? null : t.get("name");
        return JsValues.truthy(name) ? name : null;
    }

    /** {@code _started}: has any score been saved in this final? */
    boolean started(
            @Nullable Object competitionId,
            String competitionType,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object apparatus) {
        String display = competitionType.equals("competition_2") ? "Competition II" : "Competition III";
        List<Document> docs = compat.find(
                mongo.getDb(),
                "Score",
                compat.notDeleted(
                        "Score",
                        mapOf(
                                "competition",
                                competitionId,
                                "gender",
                                gender,
                                "ageGroup",
                                ageGroup,
                                "competitionType",
                                display)),
                "playerScores.apparatus playerScores.isFinalized playerScores.judgeScores");
        for (Document doc : docs) {
            for (Object row : listOf(doc, "playerScores")) {
                if (!JsValues.truthy(apparatus)
                        || Ranking.apparatusKey(JsValues.get(row, "apparatus"))
                                .equals(Ranking.apparatusKey(apparatus))) {
                    return true;
                }
            }
        }
        return false;
    }

    private @Nullable Document existing(Map<String, Object> identity) {
        return compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, identity), null);
    }

    private static Js.JsSetValue withdrawn(@Nullable Document existing) {
        List<@Nullable Object> ids = new ArrayList<>();
        for (Object w : listOf(existing, "withdrawn")) {
            ids.add(idOf(JsValues.get(w, "player")));
        }
        return new Js.JsSetValue(ids);
    }

    // ---- Competition III

    /** {@code _recomputeCategory}: each Competition III final of one gender + age group. */
    private void recomputeCategory(Document competition, @Nullable Object gender, @Nullable Object ageGroup) {
        if (!types(competition).contains("competition_3")) {
            return;
        }
        List<String> finals = offered(competition, "competition_3", gender);
        if (finals.isEmpty()) {
            return;
        }
        Inputs inputs = categoryInputs(competition, gender, ageGroup);
        List<@Nullable String> all = new ArrayList<>();
        inputs.missing().values().forEach(all::addAll);
        Map<String, Document> names = teamNames(all);
        Rulebook r = rulebooks.current();
        for (String apparatus : finals) {
            String key = Ranking.apparatusKey(apparatus);
            Map<String, Object> identity = mapOf(
                    "competition",
                    competition.get("_id"),
                    "competitionType",
                    "competition_3",
                    "gender",
                    gender,
                    "ageGroup",
                    ageGroup,
                    "apparatus",
                    apparatus);
            Document existing = existing(identity);
            List<@Nullable String> missing = inputs.missing().getOrDefault(key, List.of());
            Map<String, Object> next;
            if (!inputs.expected().containsKey(key)) {
                next = waiting(List.of("Nobody is entered on this apparatus in Competition I"));
            } else if (!missing.isEmpty()) {
                List<Object> why = new ArrayList<>();
                for (String t : missing) {
                    Object name = nameOf(names, t);
                    why.add((name != null ? JsValues.string(name) : "A team") + ": Competition I "
                            + shortApparatus(apparatus) + " not locked yet");
                }
                next = waiting(why);
            } else {
                List<Document> draws = compat.find(
                        mongo.getDb(),
                        "TieBreakDraw",
                        compat.notDeleted(
                                "TieBreakDraw",
                                mapOf(
                                        "competition",
                                        competition.get("_id"),
                                        "gender",
                                        gender,
                                        "ageGroup",
                                        ageGroup,
                                        "competitionType",
                                        "competition_1",
                                        "apparatus",
                                        apparatus)),
                        null);
                List<Object> ranked = Ranking.calculateIndividualRankings(
                        r,
                        inputs.rowsByApparatus().getOrDefault(key, List.of()),
                        "Competition I",
                        mapOf("draws", draws));
                Map<String, Object> result =
                        Qualification.apparatusFinal(ranked, mapOf("withdrawn", withdrawn(existing)));
                boolean draw = "waiting_draw".equals(result.get("status"));
                next = new LinkedHashMap<>();
                next.put("status", draw ? "waiting_draw" : "set");
                next.put("qualifiers", people(result.get("qualifiers"), ageGroup, existing, true));
                next.put("tied", people(result.get("tied"), ageGroup, null, false));
                next.put("skipped", skipped(result.get("skipped"), ageGroup));
                next.put(
                        "waitingFor",
                        draw
                                ? List.of("A tie at the last place in Competition I " + shortApparatus(apparatus)
                                        + ": record the lucky draw (Scores tab)")
                                : List.of());
            }
            store(identity, existing, next);
        }
    }

    private static Map<String, Object> waiting(List<Object> why) {
        Map<String, Object> next = new LinkedHashMap<>();
        next.put("status", "waiting");
        next.put("qualifiers", List.of());
        next.put("tied", List.of());
        next.put("skipped", List.of());
        next.put("waitingFor", why);
        return next;
    }

    private static List<Object> people(
            @Nullable Object list, @Nullable Object ageGroup, @Nullable Document existing, boolean withExisting) {
        List<Object> out = new ArrayList<>();
        for (Object q : list instanceof List<?> l ? l : List.of()) {
            out.add(person(q, ageGroup, withExisting ? existing : null));
        }
        return out;
    }

    private static List<Object> skipped(@Nullable Object list, @Nullable Object ageGroup) {
        List<Object> out = new ArrayList<>();
        for (Object q : list instanceof List<?> l ? l : List.of()) {
            Map<String, Object> p = person(q, ageGroup, null);
            p.put("reason", JsValues.get(q, "reason"));
            out.add(p);
        }
        return out;
    }

    /** {@code _person(q, ageGroup, existing)}: a stored person; with {@code existing}, its replacement mark. */
    private static Map<String, Object> person(Object q, @Nullable Object ageGroup, @Nullable Document existing) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("player", JsValues.get(q, "playerId"));
        p.put("team", JsValues.get(q, "teamId"));
        p.put("playerName", JsValues.get(q, "playerName"));
        p.put("rank", JsValues.get(q, "rank"));
        p.put("score", JsValues.get(q, "score"));
        p.put("sourceAgeGroup", ageGroup);
        if (existing != null) {
            Object before = null;
            for (Object b : listOf(existing, "qualifiers")) {
                if (QualificationReads.sameId(JsValues.get(b, "player"), JsValues.get(q, "playerId"))) {
                    before = b;
                    break;
                }
            }
            boolean wasReplacement = !listOf(existing, "withdrawn").isEmpty()
                    && before == null
                    && JsValues.truthy(existing.get("computedAt"));
            p.put(
                    "replacement",
                    before != null ? JsValues.truthy(JsValues.get(before, "replacement")) : wasReplacement);
        }
        return p;
    }

    // ---- Competition II

    /** {@code _recomputeAllRound}: one All ages final per gender, or one per age group on a per-age meet. */
    private void recomputeAllRound(Document competition, @Nullable Object gender, @Nullable Object onlyAgeGroup) {
        List<Object> groups = ageGroups(competition, gender);
        if (Eligibility.runsAllAges(competition)) {
            recomputeAllRoundFinal(competition, gender, Eligibility.ALL_AGES, groups);
            return;
        }
        for (Object ageGroup : JsValues.truthy(onlyAgeGroup) ? List.of(onlyAgeGroup) : groups) {
            recomputeAllRoundFinal(competition, gender, ageGroup, List.of(ageGroup));
        }
    }

    /** {@code _recomputeAllRoundFinal}: the top of each source age group by their Competition I total. */
    private void recomputeAllRoundFinal(
            Document competition, @Nullable Object gender, @Nullable Object finalAgeGroup, List<Object> sources) {
        Map<String, Object> identity = mapOf(
                "competition",
                competition.get("_id"),
                "competitionType",
                "competition_2",
                "gender",
                gender,
                "ageGroup",
                finalAgeGroup,
                "apparatus",
                null);
        Document existing = existing(identity);
        Js.JsSetValue withdrawn = withdrawn(existing);
        List<String> apparatusOfGender = offered(competition, "competition_1", gender);
        List<Map<String, Object>> slices = new ArrayList<>();
        List<Object> qualifiers = new ArrayList<>();
        List<Object> tied = new ArrayList<>();
        List<Object> skipped = new ArrayList<>();
        List<Object> waitingFor = new ArrayList<>();
        boolean unstarted = existing != null
                && !JsValues.truthy(existing.get("finalizedAt"))
                && !JsValues.truthy(existing.get("frozenAt"));
        boolean anyEntered = false;
        Rulebook r = rulebooks.current();
        for (Object ageGroup : sources) {
            Inputs inputs = categoryInputs(competition, gender, ageGroup);
            List<Map.Entry<String, List<@Nullable String>>> blocking = new ArrayList<>();
            for (Map.Entry<String, List<@Nullable String>> e : inputs.missing().entrySet()) {
                if (!e.getValue().isEmpty()) {
                    blocking.add(e);
                }
            }
            if (!inputs.expected().isEmpty()) {
                anyEntered = true;
            }
            if (inputs.expected().isEmpty()) {
                if (sources.size() == 1) {
                    if (unstarted) {
                        deleteFinal(Objects.requireNonNull(existing));
                    }
                    if (existing == null || unstarted) {
                        return;
                    }
                    waitingFor.add("Nobody is entered in this age group in Competition I");
                }
                continue;
            }
            if (!blocking.isEmpty()) {
                List<@Nullable String> ids = new ArrayList<>();
                blocking.forEach(e -> ids.addAll(e.getValue()));
                Map<String, Document> names = teamNames(ids);
                List<Object> reasons = new ArrayList<>();
                for (Map.Entry<String, List<@Nullable String>> e : blocking) {
                    for (String t : e.getValue()) {
                        Object name = nameOf(names, t);
                        reasons.add(groupLabel(ageGroup, competition) + ": "
                                + (name != null ? JsValues.string(name) : "a team")
                                + " has not locked Competition I " + shortApparatus(e.getKey()));
                    }
                }
                slices.add(slice(ageGroup, "waiting", reasons));
                waitingFor.addAll(reasons);
                continue;
            }
            Map<String, Object> rows = new LinkedHashMap<>();
            for (String name : apparatusOfGender) {
                String key = Ranking.apparatusKey(name);
                rows.put(key, inputs.rowsByApparatus().getOrDefault(key, List.of()));
            }
            List<Object> drawOrder = new ArrayList<>();
            for (Object d : listOf(existing, "drawOrders")) {
                if (Objects.equals(JsValues.get(d, "ageGroup"), ageGroup)) {
                    for (Object id : listOf(d, "order")) {
                        drawOrder.add(idOf(id));
                    }
                    break;
                }
            }
            Map<String, Object> result =
                    Qualification.allRoundAgeGroup(r, rows, mapOf("withdrawn", withdrawn, "drawOrder", drawOrder));
            boolean draw = "waiting_draw".equals(result.get("status"));
            String drawNote =
                    groupLabel(ageGroup, competition) + ": a tie for the last place — record the draw on this final";
            slices.add(slice(ageGroup, draw ? "waiting_draw" : "set", draw ? List.of(drawNote) : List.of()));
            if (draw) {
                waitingFor.add(drawNote);
            }
            qualifiers.addAll(people(result.get("qualifiers"), ageGroup, existing, true));
            tied.addAll(people(result.get("tied"), ageGroup, null, false));
            skipped.addAll(skipped(result.get("skipped"), ageGroup));
        }
        if ((!anyEntered && sources.size() > 1) || sources.isEmpty()) {
            if (existing == null) {
                return;
            }
            if (unstarted) {
                deleteFinal(existing);
                return;
            }
        }
        String status = !slices.isEmpty() && slices.stream().allMatch(s -> "set".equals(s.get("status")))
                ? "set"
                : slices.stream().anyMatch(s -> "waiting_draw".equals(s.get("status"))) ? "waiting_draw" : "waiting";
        Map<String, Object> next = new LinkedHashMap<>();
        next.put("status", status);
        next.put("qualifiers", qualifiers);
        next.put("tied", tied);
        next.put("skipped", skipped);
        next.put("slices", slices);
        next.put("waitingFor", waitingFor);
        store(identity, existing, next);
    }

    private static Map<String, Object> slice(@Nullable Object ageGroup, String status, List<Object> waitingFor) {
        return mapOf("ageGroup", ageGroup, "status", status, "waitingFor", waitingFor);
    }

    // ---- storing

    /** {@code _store}: a list follows Competition I until its final is finalized or started; then it only warns. */
    private void store(Map<String, Object> identity, @Nullable Document existing, Map<String, Object> next) {
        boolean started = started(
                identity.get("competition"),
                (String) Objects.requireNonNull(identity.get("competitionType")),
                identity.get("gender"),
                identity.get("ageGroup"),
                identity.get("apparatus"));
        boolean hasList = existing != null && JsValues.truthy(existing.get("computedAt"));
        Object frozenBefore = existing == null ? null : existing.get("frozenAt");
        Map<String, Object> fields = new LinkedHashMap<>();
        if (!hasList && started) {
            fields.putAll(next);
            fields.put("computedAt", now());
            fields.put("frozenAt", JsValues.truthy(frozenBefore) ? frozenBefore : now());
            fields.put("staleSince", null);
            fields.put("staleNote", "");
        } else if (started || (existing != null && JsValues.truthy(existing.get("finalizedAt")))) {
            boolean changed = !sameQualifiers(listOf(existing, "qualifiers"), listOf(next, "qualifiers"));
            if (started) {
                fields.put("frozenAt", JsValues.truthy(frozenBefore) ? frozenBefore : now());
            }
            Object staleBefore = existing == null ? null : existing.get("staleSince");
            fields.put("staleSince", changed ? (JsValues.truthy(staleBefore) ? staleBefore : now()) : null);
            fields.put(
                    "staleNote",
                    changed
                            ? (started
                                    ? "A Competition I correction would change who qualified, but this final has already started."
                                    : "A Competition I correction would change who qualified since this final was finalized. A Super Admin can reopen it to recompute.")
                            : "");
        } else {
            fields.putAll(next);
            fields.put("computedAt", now());
            fields.put("frozenAt", null);
            fields.put("staleSince", null);
            fields.put("staleNote", "");
        }
        upsertFinal(identity, fields);
    }

    /** qualification.util.js {@code sameQualifiers}: the same players in the same order. */
    private static boolean sameQualifiers(List<?> a, List<?> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!Objects.equals(idOf(JsValues.get(a.get(i), "player")), idOf(JsValues.get(b.get(i), "player")))) {
                return false;
            }
        }
        return true;
    }

    /** {@code this.qualifications.model.deleteOne({ _id })}. */
    private void deleteFinal(Document existing) {
        mongo.getDb().getCollection("qualifications").deleteOne(new Document("_id", existing.get("_id")));
    }

    /** qualification.repository.js {@code upsertFinal(identity, fields)}: {@code $set} of both, upserted. */
    private void upsertFinal(Map<String, Object> identity, Map<String, Object> fields) {
        Map<String, Object> set = new LinkedHashMap<>(identity);
        set.putAll(fields);
        compat.findOneAndUpsert(mongo.getDb(), MODEL, identity, Map.of("$set", set));
    }

    /** {@code _syncEntries(competitionId, gender)}: each entry's Competition II / III apparatus from the finalized finals. */
    void syncEntries(@Nullable Object competitionId, @Nullable Object gender) {
        Document competition = Objects.requireNonNull(competition(competitionId));
        List<Document> docs = new ArrayList<>();
        for (Document d : compat.find(
                mongo.getDb(),
                MODEL,
                compat.notDeleted(MODEL, mapOf("competition", competitionId, "gender", gender)),
                null)) {
            if (JsValues.truthy(d.get("finalizedAt"))) {
                docs.add(d);
            }
        }
        Set<@Nullable String> allRound = new java.util.HashSet<>();
        Map<String, List<String>> apparatusOf = new HashMap<>();
        for (Document d : docs) {
            boolean two = "competition_2".equals(d.get("competitionType"));
            boolean three = "competition_3".equals(d.get("competitionType"));
            for (Object q : listOf(d, "qualifiers")) {
                String id = idOf(JsValues.get(q, "player"));
                if (two) {
                    allRound.add(id);
                }
                if (three) {
                    apparatusOf
                            .computeIfAbsent(String.valueOf(id), k -> new ArrayList<>())
                            .add(JsValues.string(d.get("apparatus")));
                }
            }
        }
        List<String> iiApparatus = offered(competition, "competition_2", gender);
        List<?> types = types(competition);
        for (Object rt : listOf(competition, "registeredTeams")) {
            if (!submitted(rt)) {
                continue;
            }
            for (Object entry : listOf(rt, "players")) {
                Object player = JsValues.get(entry, "player");
                if (!Objects.equals(JsValues.get(entry, "gender"), gender) || !JsValues.truthy(player)) {
                    continue;
                }
                String id = idOf(player);
                Map<String, List<String>> current = SquadApparatus.canonical(JsValues.get(entry, "apparatus"), types);
                Map<String, List<String>> want = new LinkedHashMap<>(current);
                want.remove("competition_2");
                want.remove("competition_3");
                if (types.contains("competition_2") && allRound.contains(id) && !iiApparatus.isEmpty()) {
                    want.put("competition_2", new ArrayList<>(iiApparatus));
                }
                if (types.contains("competition_3") && apparatusOf.containsKey(String.valueOf(id))) {
                    want.put(
                            "competition_3", new ArrayList<>(new LinkedHashSet<>(apparatusOf.get(String.valueOf(id)))));
                }
                if (!sortKeys(current).equals(sortKeys(want))) {
                    updateApparatus(competitionId, JsValues.get(rt, "team"), player, want);
                }
            }
        }
    }

    /** {@code sortKeys(object)}: the keys sorted, each list sorted (UTF-16 order, as JS's default sort). */
    private static Map<String, List<String>> sortKeys(Map<String, List<String>> object) {
        Map<String, List<String>> out = new TreeMap<>();
        object.forEach((k, v) -> {
            List<String> sorted = new ArrayList<>(v);
            sorted.sort(null);
            out.put(k, sorted);
        });
        return out;
    }

    /**
     * competition.repository.js {@code updatePlayerInRegistration(competitionId, teamId, playerId, { apparatus })}:
     * that team's entry for the player, by array filters (the path is Mixed: stored as given); Mongoose's timestamps
     * add {@code updatedAt}.
     */
    private void updateApparatus(
            @Nullable Object competitionId,
            @Nullable Object teamId,
            @Nullable Object playerId,
            Map<String, List<String>> want) {
        ObjectId team = new ObjectId(JsValues.string(idOf(teamId)));
        ObjectId player = new ObjectId(JsValues.string(idOf(playerId)));
        Document filter = new Document("_id", competitionId instanceof String s ? new ObjectId(s) : competitionId)
                .append("isDeleted", new Document("$ne", true))
                .append("registeredTeams.team", team)
                .append("registeredTeams.players.player", player);
        Document set = new Document("registeredTeams.$[registration].players.$[entry].apparatus", new Document(want))
                .append("updatedAt", now());
        com.mongodb.client.model.UpdateOptions options = new com.mongodb.client.model.UpdateOptions()
                .arrayFilters(List.of(new Document("registration.team", team), new Document("entry.player", player)));
        mongo.getDb().getCollection("competitions").updateOne(filter, new Document("$set", set), options);
    }
}
