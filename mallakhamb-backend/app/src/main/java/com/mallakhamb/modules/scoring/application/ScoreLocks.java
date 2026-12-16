package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.rulebook.Rulebook;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.engines.scoring.Scoring;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.model.UpdateOptions;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * scoring.service.js's sheet locks: {@code unlockScoreAsAdmin}, {@code unlockPlayerForJudges},
 * {@code restoreSlipEdits}, {@code restoreSlipEditsAsSenior} and {@code lockScoresForAgeGroup}. The reopen and
 * edit-restore broadcasts wait for Stage 5.
 */
@Service
public class ScoreLocks {

    /** judge-slip.util.js {@code SLIP_EDIT_LIMIT}. */
    public static final int SLIP_EDIT_LIMIT = 3;

    /** The slip roles each panel seat writes. */
    private static final Map<String, List<String>> ROLES_BY_TYPE = Map.of(
            "Senior Judge", List.of("SR_JUDGE", "CHIEF"),
            "Judge 1", List.of("J1"),
            "Judge 2", List.of("J2"),
            "Judge 3", List.of("J3"),
            "Judge 4", List.of("J4"));

    private static final String MODEL = "Score";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final ScoreChanges changes;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public ScoreLocks(
            MongoTemplate mongo, MongooseCompat compat, ScoreChanges changes, RulebookRegistry rulebooks, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.changes = changes;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    /** A sheet by id (a value that is not an id is Mongoose's CastError), or 404 when gone or of another meet. */
    private Document sheet(String scoreId, @Nullable String competitionId) {
        Document doc = compat.findById(mongo.getDb(), MODEL, scoreId, null);
        if (doc == null || !inCompetition(doc, competitionId)) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Score not found", Map.of());
        }
        return doc;
    }

    /** {@code _inCompetition(doc, competitionId)}: no meet given, no restriction. */
    private static boolean inCompetition(Document doc, @Nullable String competitionId) {
        return competitionId == null
                || competitionId.isEmpty()
                || JsValues.string(doc.get("competition")).equals(competitionId);
    }

    /** The athlete's row: the first with this player, on this apparatus when one is named. */
    private static int rowIndex(Document doc, String playerId, @Nullable String apparatus) {
        List<?> rows = doc.get("playerScores") instanceof List<?> l ? l : List.of();
        String wanted = Ranking.apparatusKey(apparatus);
        for (int i = 0; i < rows.size(); i++) {
            Object ps = rows.get(i);
            if (JsValues.string(JsValues.get(ps, "playerId")).equals(playerId)
                    && (apparatus == null
                            || apparatus.isEmpty()
                            || Ranking.apparatusKey(JsValues.get(ps, "apparatus"))
                                    .equals(wanted))) {
                return i;
            }
        }
        throw ApiException.of(ErrorCode.NOT_FOUND, "Player score not found", Map.of());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> hydratedRow(Map<String, Object> hydrated, int i) {
        return (Map<String, Object>) ((List<?>) Objects.requireNonNull(hydrated.get("playerScores"))).get(i);
    }

    /** {@code unlockScoreAsAdmin(scoreId, adminId, { competitionId })}. */
    public Map<String, Object> unlockSheet(String scoreId, Object adminId, @Nullable String competitionId) {
        Document doc = sheet(scoreId, competitionId);
        Document set = new Document("isLocked", false)
                .append("lockedApparatus", new ArrayList<>())
                // an athlete marked absent stays final: only the per-athlete unlock clears that
                .append("playerScores.$[open].isFinalized", false)
                .append("unlockedBy", adminId)
                .append("unlockedAt", Date.from(clock.instant()));
        mongo.getDb()
                .getCollection(compat.model(MODEL).collection())
                .updateOne(
                        new Document("_id", doc.get("_id")),
                        new Document("$set", set),
                        new UpdateOptions()
                                .arrayFilters(List.of(new Document("open.isAbsent", new Document("$ne", true)))));
        changes.after(compat.hydrated(MODEL, doc));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("message", "Score unlocked successfully");
        out.put("scoreId", scoreId);
        out.put("isLocked", false);
        return out;
    }

    /** {@code unlockPlayerForJudges(scoreId, { playerId, apparatus }, actorId, { competitionId })}. */
    public Map<String, Object> unlockAthlete(
            String scoreId,
            String playerId,
            @Nullable String apparatus,
            Object actorId,
            @Nullable String competitionId) {
        Document doc = sheet(scoreId, competitionId);
        int i = rowIndex(doc, playerId, apparatus);
        Map<String, Object> hydrated = compat.hydrated(MODEL, doc);
        Map<String, Object> row = hydratedRow(hydrated, i);
        String rowApparatus = Ranking.apparatusKey(row.get("apparatus"));
        String at = "playerScores." + i + ".";
        Document set = new Document(at + "isFinalized", false);
        if (JsValues.truthy(row.get("isAbsent"))) {
            // reopening an athlete marked absent un-marks them
            set.append(at + "isAbsent", false).append(at + "time", "");
        }
        List<Object> locked = new ArrayList<>();
        if (hydrated.get("lockedApparatus") instanceof List<?> l) {
            for (Object a : l) {
                if (!Ranking.apparatusKey(a).equals(rowApparatus)) {
                    locked.add(a);
                }
            }
        }
        Date now = Date.from(clock.instant());
        set.append("lockedApparatus", locked)
                .append("isLocked", false)
                .append("unlockedBy", actorId)
                .append("unlockedAt", now)
                .append("updatedAt", now); // the schema's pre-save hook
        compat.saveTracked(mongo.getDb(), MODEL, doc, set, List.of(at + "finalizedAt"));
        changes.after(hydrated);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scoreId", JsValues.string(doc.get("_id")));
        out.put("playerId", JsValues.string(row.get("playerId")));
        out.put("playerName", row.get("playerName"));
        out.put("apparatus", JsValues.truthy(row.get("apparatus")) ? row.get("apparatus") : null);
        out.put("isFinalized", false);
        out.put("isLocked", false);
        out.put("lockedApparatus", locked);
        return out;
    }

    /** {@code restoreSlipEdits(scoreId, { playerId, apparatus, judgeType }, actorId, { competitionId })}. */
    public Map<String, Object> restoreEdits(
            String scoreId,
            String playerId,
            @Nullable String apparatus,
            @Nullable String judgeType,
            @Nullable String competitionId) {
        Document doc = sheet(scoreId, competitionId);
        int i = rowIndex(doc, playerId, apparatus);
        Map<String, Object> hydrated = compat.hydrated(MODEL, doc);
        Map<String, Object> row = hydratedRow(hydrated, i);
        List<String> roles = JsValues.truthy(judgeType) ? ROLES_BY_TYPE.getOrDefault(judgeType, List.of()) : null;
        int restored = 0;
        if (row.get("judgeSlips") instanceof List<?> slips) {
            for (Object s : slips) {
                if (!(s instanceof Map<?, ?> m)
                        || (roles != null && !roles.contains(String.valueOf(m.get("judgeRole"))))) {
                    continue;
                }
                double count = Js.toNumber(m.get("editCount"));
                if (!Double.isNaN(count) && count > 0) {
                    restored++;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> slip = (Map<String, Object>) m;
                slip.put("editCount", 0);
            }
        }
        // markModified('playerScores'): the whole array, every row as init left it
        Document set = new Document("playerScores", hydrated.get("playerScores"))
                .append("updatedAt", Date.from(clock.instant()));
        compat.saveTracked(mongo.getDb(), MODEL, doc, set, List.of());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scoreId", JsValues.string(doc.get("_id")));
        out.put("playerId", JsValues.string(row.get("playerId")));
        out.put("playerName", row.get("playerName"));
        out.put("apparatus", JsValues.truthy(row.get("apparatus")) ? row.get("apparatus") : null);
        out.put("judgeType", JsValues.truthy(judgeType) ? judgeType : null);
        out.put("slipsRestored", restored);
        out.put("editLimit", SLIP_EDIT_LIMIT);
        return out;
    }

    /** {@code restoreSlipEditsAsSenior(scoreId, { playerId, apparatus, judgeType }, judgeUser, assignments)}. */
    public Map<String, Object> restoreEditsAsSenior(
            String scoreId,
            String playerId,
            @Nullable String apparatus,
            String judgeType,
            List<Map<String, Object>> assignments) {
        Document doc = sheet(scoreId, null);
        int i = rowIndex(doc, playerId, apparatus);
        Map<String, Object> row = hydratedRow(compat.hydrated(MODEL, doc), i);
        Map<String, Object> seat = resolveAssignment(assignments, doc, row.get("apparatus"));
        if (seat == null || !"Senior Judge".equals(seat.get("judgeType"))) {
            throw ApiException.of(
                    ErrorCode.AUTHORIZATION_ERROR,
                    "Only the Senior Judge of this panel can unlock a judge's edits",
                    Map.of());
        }
        String rowApparatus = Ranking.apparatusKey(row.get("apparatus"));
        boolean apparatusLocked = doc.get("lockedApparatus") instanceof List<?> l
                && l.stream().anyMatch(a -> Ranking.apparatusKey(a).equals(rowApparatus));
        if (JsValues.truthy(row.get("isFinalized")) || JsValues.truthy(doc.get("isLocked")) || apparatusLocked) {
            throw ApiException.of(
                    ErrorCode.CONFLICT, "This athlete's scores are already submitted and locked", Map.of());
        }
        List<String> roles = ROLES_BY_TYPE.getOrDefault(judgeType, List.of());
        Object slip = null;
        if (row.get("judgeSlips") instanceof List<?> slips) {
            slip = slips.stream()
                    .filter(s -> roles.contains(String.valueOf(JsValues.get(s, "judgeRole"))))
                    .findFirst()
                    .orElse(null);
        }
        double used = slip == null ? 0 : Js.toNumber(JsValues.get(slip, "editCount"));
        if (slip == null || Double.isNaN(used) || used < SLIP_EDIT_LIMIT) {
            throw ApiException.of(ErrorCode.CONFLICT, judgeType + " still has edits left on this athlete", Map.of());
        }
        return restoreEdits(
                scoreId,
                playerId,
                JsValues.string(row.get("apparatus")),
                judgeType,
                JsValues.string(doc.get("competition")));
    }

    /**
     * judge-assignment.util.js {@code resolveAssignment(assignments, { competition, gender, ageGroup, competitionType,
     * apparatus })}: the seats covering the sheet's category and the row's apparatus, the apparatus-scoped one first,
     * then the lowest judgeNo.
     */
    private static @Nullable Map<String, Object> resolveAssignment(
            List<Map<String, Object>> assignments, Document doc, @Nullable Object apparatus) {
        String wantedType = RunningOrder.toCompetitionTypeSlug(doc.get("competitionType"));
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> a : assignments) {
            if (!JsValues.string(a.get("competition")).equals(JsValues.string(doc.get("competition")))
                    || (JsValues.truthy(doc.get("gender")) && !Objects.equals(a.get("gender"), doc.get("gender")))
                    || (JsValues.truthy(doc.get("ageGroup"))
                            && !Objects.equals(a.get("ageGroup"), doc.get("ageGroup")))) {
                continue;
            }
            List<?> types = a.get("competitionTypes") instanceof List<?> l ? l : List.of();
            if (!types.isEmpty()
                    && types.stream().map(RunningOrder::toCompetitionTypeSlug).noneMatch(wantedType::equals)) {
                continue;
            }
            if (JsValues.truthy(apparatus)
                    && JsValues.truthy(a.get("apparatus"))
                    && !Objects.equals(a.get("apparatus"), apparatus)) {
                continue;
            }
            matches.add(a);
        }
        return matches.stream()
                .min(java.util.Comparator.comparingInt(
                                (Map<String, Object> x) -> JsValues.truthy(x.get("apparatus")) ? 0 : 1)
                        .thenComparingDouble(
                                x -> JsValues.truthy(x.get("judgeNo")) ? Js.toNumber(x.get("judgeNo")) : 99))
                .orElse(null);
    }

    /** {@code lockScoresForAgeGroup(competitionId, ageGroup, adminId)}. */
    public Map<String, Object> lockAgeGroup(@Nullable String competitionId, @Nullable Object ageGroup, Object adminId) {
        Document meet = competitionId == null
                ? null
                : compat.findOne(
                        mongo.getDb(),
                        "Competition",
                        compat.notDeleted("Competition", Map.of("_id", competitionId)),
                        null);
        if (meet == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Competition not found", Map.of());
        }
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("competition", competitionId);
        filter.put("ageGroup", ageGroup);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("isLocked", true);
        set.put("lockedBy", adminId);
        set.put("lockedAt", Date.from(clock.instant()));
        compat.updateMany(mongo.getDb(), MODEL, compat.notDeleted(MODEL, filter), Map.of("$set", set));
        Map<String, Object> hook = new LinkedHashMap<>();
        hook.put("competition", competitionId);
        hook.put("competitionType", "Competition I");
        hook.put("gender", null);
        hook.put("ageGroup", ageGroup);
        changes.after(hook);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", "Scores locked successfully");
        return out;
    }

    /**
     * {@code recalculateScores(competitionId, ageGroup, adminId)}: every sheet of the meet's age group with rows,
     * each row recomputed ({@code calculateCompletePlayerScore}) and the rows written back whole, cast by the schema.
     *
     * <p>shortcut: Node's update runs the schema's validators ({@code runValidators}), not ported; the engine only
     * writes marks within range, so only a row stored invalid by hand would differ (Node answers 400, after writing the
     * sheets before it). Revisit if such data turns up.
     */
    public Map<String, Object> recalculate(@Nullable String competitionId, @Nullable Object ageGroup, Object adminId) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("competition", competitionId);
        filter.put("ageGroup", ageGroup);
        Rulebook r = rulebooks.current();
        int recalculated = 0;
        for (Document doc : compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, filter), null)) {
            if (!(doc.get("playerScores") instanceof List<?> rows) || rows.isEmpty()) {
                continue;
            }
            List<Object> updated = new ArrayList<>();
            for (Object row : rows) {
                updated.add(Scoring.calculateCompletePlayerScore(r, row, Js.UNDEFINED));
            }
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("playerScores", updated);
            set.put("recalculatedBy", adminId);
            set.put("recalculatedAt", Date.from(clock.instant()));
            compat.updateOne(mongo.getDb(), MODEL, Map.of("_id", doc.get("_id")), Map.of("$set", set), false);
            recalculated++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("recalculated", recalculated);
        out.put("message", recalculated + " score documents recalculated");
        return out;
    }

    /** The id an actor writes as {@code unlockedBy} / {@code lockedBy}. */
    public static Object actorId(@Nullable Object id) {
        return id instanceof String s && ObjectId.isValid(s) ? new ObjectId(s) : Objects.requireNonNull(id);
    }
}
