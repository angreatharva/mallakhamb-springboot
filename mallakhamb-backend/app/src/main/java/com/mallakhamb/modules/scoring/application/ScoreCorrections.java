package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.engines.scoring.Scoring;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.text.LocaleCompare;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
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
 * score-correction.service.js: the owner lists a meet's scored rows, corrects one (the final recomputed by the
 * competition-day engine) or reopens an athlete for the judges; each change a correction in History. The
 * {@code scores_saved_notification} broadcast waits for Stage 5.
 */
@Service
public class ScoreCorrections {

    private static final String MODEL = "Score";
    private static final List<String> JUDGE_FIELDS = List.of("seniorJudge", "judge1", "judge2", "judge3", "judge4");
    private static final Map<String, String> FIELD_BY_ROLE =
            Map.of("SR_JUDGE", "seniorJudge", "J1", "judge1", "J2", "judge2", "J3", "judge3", "J4", "judge4");
    /** {@code SECTIONS}: each slip section and its ceiling, in Node's order. */
    private static final List<Map.Entry<String, Double>> SECTIONS = List.of(
            Map.entry("difficultyScore", 3.8), Map.entry("combinationScore", 1.6), Map.entry("executionScore", 4.4));

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Corrections corrections;
    private final ScoreLocks locks;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public ScoreCorrections(
            MongoTemplate mongo,
            MongooseCompat compat,
            Corrections corrections,
            ScoreLocks locks,
            RulebookRegistry rulebooks,
            Clock clock,
            ScoreBroadcasts broadcasts,
            com.mallakhamb.modules.qualification.application.QualificationRecompute qualification) {
        this.mongo = mongo;
        this.compat = compat;
        this.corrections = corrections;
        this.locks = locks;
        this.rulebooks = rulebooks;
        this.clock = clock;
        this.broadcasts = broadcasts;
        this.qualification = qualification;
    }

    private final ScoreBroadcasts broadcasts;
    private final com.mallakhamb.modules.qualification.application.QualificationRecompute qualification;

    /** {@code Number((Number(n) || 0).toFixed(2))}. */
    private static double r2(@Nullable Object n) {
        return Js.fixed(num(n), 2);
    }

    private static double r3(@Nullable Object n) {
        return Js.fixed(num(n), 3);
    }

    private static double num(@Nullable Object n) {
        double d = Js.toNumber(n);
        return Double.isNaN(d) ? 0 : d;
    }

    /** mongoose {@code isValidObjectId}: a 24-character hex string, an ObjectId or a number. */
    private static boolean validId(@Nullable Object v) {
        return v instanceof ObjectId
                || v instanceof Number
                || (v instanceof String s && s.length() == 24 && ObjectId.isValid(s));
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException notFound(String resource) {
        return ApiException.of(ErrorCode.NOT_FOUND, resource + " not found", Map.of());
    }

    /** A number in [0, max], or a 400 naming the field. */
    private static double bounded(@Nullable Object value, double max, String label) {
        double n = Js.toNumber(value);
        if (!Double.isFinite(n) || n < 0 || n > max) {
            throw invalid(label + " must be between 0 and " + Js.string(max));
        }
        return n;
    }

    /** {@code v ?? fallback}: an absent key and null alike. */
    private static @Nullable Object nullish(Map<?, ?> m, String key, @Nullable Object fallback) {
        Object v = m.get(key);
        return v != null ? v : fallback;
    }

    /** {@code snapshot(row)}: what a correction can change, for the before/after record. */
    static Map<String, Object> snapshot(Map<?, ?> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> marks = new LinkedHashMap<>();
        for (String f : JUDGE_FIELDS) {
            marks.put(f, r2(JsValues.get(row.get("judgeScores"), f)));
        }
        out.put("judgeScores", marks);
        List<Object> slips = new ArrayList<>();
        if (row.get("judgeSlips") instanceof List<?> l) {
            for (Object o : l) {
                Map<?, ?> s = o instanceof Map<?, ?> m ? m : Map.of();
                Map<String, Object> slip = new LinkedHashMap<>();
                copyKey(s, "judgeRole", slip, "role");
                copyKey(s, "difficultyScore", slip, "d");
                copyKey(s, "combinationScore", slip, "c");
                copyKey(s, "executionScore", slip, "e");
                copyKey(s, "bonusScore", slip, "b");
                copyKey(s, "total", slip, "total");
                slips.add(slip);
            }
        }
        out.put("slips", slips);
        out.put("time", nullish(row, "time", null));
        out.put("deduction", nullish(row, "deduction", 0));
        out.put("otherDeduction", nullish(row, "otherDeduction", 0));
        out.put("averageMarks", nullish(row, "averageMarks", null));
        out.put("baseScoreApplied", JsValues.truthy(row.get("baseScoreApplied")));
        out.put("finalScore", nullish(row, "finalScore", null));
        return out;
    }

    /** {@code to[toKey] = from[fromKey]}, an undefined value left out (as JSON drops it). */
    private static void copyKey(Map<?, ?> from, String fromKey, Map<String, Object> to, String toKey) {
        if (from.containsKey(fromKey)) {
            to.put(toKey, from.get(fromKey));
        }
    }

    /** {@code list({ competitionId, gender, ageGroup, competitionType, teamId, q })}. */
    public List<Map<String, Object>> list(Map<String, Object> query) {
        Object competitionId = query.get("competitionId");
        if (!validId(competitionId)) {
            throw invalid("Choose a competition");
        }
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("competition", competitionId);
        for (String key : List.of("gender", "ageGroup", "competitionType")) {
            if (JsValues.truthy(query.get(key))) {
                filter.put(key, query.get(key));
            }
        }
        Object teamId = query.get("teamId");
        if (JsValues.truthy(teamId)) {
            if (!validId(teamId)) {
                throw invalid("Invalid team");
            }
            filter.put("teamId", teamId);
        }
        List<Document> sheets = compat.find(mongo.getDb(), MODEL, filter, null);
        compat.populate(mongo.getDb(), MODEL, sheets, "teamId", "name");
        Object q = query.get("q");
        Pattern rx = null;
        if (JsValues.truthy(q)) {
            String escaped = JsValues.string(q).replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
            // shortcut: the slice can split an escape and Node then answers 500; Java matches the rest literally
            rx = Pattern.compile(
                    escaped.substring(0, Math.min(60, escaped.length())),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Document sheet : sheets) {
            List<?> playerScores = sheet.get("playerScores") instanceof List<?> l ? l : List.of();
            for (Object o : playerScores) {
                Map<?, ?> row = o instanceof Map<?, ?> m ? m : Map.of();
                String name = JsValues.truthy(row.get("playerName")) ? JsValues.string(row.get("playerName")) : "";
                if (rx != null && !rx.matcher(name).find()) {
                    continue;
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("scoreId", sheet.get("_id"));
                copyKey(row, "_id", out, "rowId");
                copyKey(row, "playerId", out, "playerId");
                copyKey(row, "playerName", out, "playerName");
                Object team = sheet.get("teamId");
                if (JsValues.truthy(team)) {
                    Map<String, Object> t = new LinkedHashMap<>();
                    Object id = JsValues.get(team, "_id");
                    t.put("_id", JsValues.truthy(id) ? id : team);
                    Object teamName = JsValues.get(team, "name");
                    t.put("name", JsValues.truthy(teamName) ? teamName : null);
                    out.put("team", t);
                } else {
                    out.put("team", null);
                }
                copyKey(sheet, "gender", out, "gender");
                copyKey(sheet, "ageGroup", out, "ageGroup");
                copyKey(sheet, "competitionType", out, "competitionType");
                copyKey(row, "apparatus", out, "apparatus");
                out.put("panelSize", nullish(row, "panelSize", null));
                out.put("isLocked", JsValues.truthy(sheet.get("isLocked")));
                out.put("isFinalized", JsValues.truthy(row.get("isFinalized")));
                out.putAll(snapshot(row));
                out.put("executionAverage", nullish(row, "executionAverage", null));
                out.put("toleranceUsed", nullish(row, "toleranceUsed", null));
                rows.add(out);
            }
        }
        JsSort.sort(rows, (a, b) -> {
            int c = LocaleCompare.compare(text(a, "ageGroup"), text(b, "ageGroup"));
            if (c != 0) {
                return c;
            }
            c = LocaleCompare.compare(text(a, "apparatus"), text(b, "apparatus"));
            return c != 0 ? c : num(b.get("finalScore")) - num(a.get("finalScore"));
        });
        return rows;
    }

    private static String text(Map<String, Object> m, String key) {
        return JsValues.truthy(m.get(key)) ? JsValues.string(m.get(key)) : "";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(@Nullable Object v) {
        return v instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }

    /** {@code correct(actor, scoreId, rowId, body)}: one row corrected and saved, then the finals it feeds. */
    public Map<String, Object> correct(
            Corrections.Actor actor, String scoreId, String rowId, Map<String, Object> body) {
        String reason = Corrections.requireReason(body.get("reason"));
        if (!validId(scoreId) || !validId(rowId)) {
            throw invalid("Invalid score");
        }
        Document sheet = compat.findById(mongo.getDb(), MODEL, scoreId, null);
        if (sheet == null) {
            throw notFound("Score sheet");
        }
        Map<String, Object> hydrated = compat.hydrated(MODEL, sheet);
        Map<String, Object> row = null;
        if (hydrated.get("playerScores") instanceof List<?> rows) {
            for (Object o : rows) {
                if (rowId.equals(JsValues.string(JsValues.get(o, "_id")))) {
                    row = map(o);
                    break;
                }
            }
        }
        if (row == null) {
            throw notFound("Score row");
        }
        Map<String, Object> before = snapshot(row);
        Map<String, Object> marks = map(row.get("judgeScores"));
        row.put("judgeScores", marks);
        List<Object> slips = row.get("judgeSlips") instanceof List<?> l ? new ArrayList<>(l) : List.of();

        boolean touched = false;
        if (body.get("slips") instanceof List<?> edits) {
            for (Object e : edits) {
                Map<?, ?> edit = e instanceof Map<?, ?> m ? m : Map.of();
                Map<String, Object> slip = null;
                for (Object s : slips) {
                    if (Objects.equals(JsValues.get(s, "judgeRole"), edit.get("judgeRole"))) {
                        slip = map(s);
                        break;
                    }
                }
                if (slip == null) {
                    throw invalid("No " + JsValues.string(edit.get("judgeRole")) + " slip on this score");
                }
                for (Map.Entry<String, Double> section : SECTIONS) {
                    String key = section.getKey();
                    if (edit.containsKey(key)) {
                        slip.put(key, bounded(edit.get(key), section.getValue(), key.replace("Score", "")));
                    }
                }
                if (edit.containsKey("executionScore")) {
                    double ex = num(slip.get("executionScore"));
                    if (Math.floor(ex * 20 + 0.5) / 20 != ex) {
                        throw invalid("Execution must be in steps of 0.05");
                    }
                }
                if (edit.containsKey("bonusScore")) {
                    double bonus = Js.toNumber(edit.get("bonusScore"));
                    if (bonus != 0 && bonus != 0.2) {
                        throw invalid("Bonus is 0 or 0.20");
                    }
                    slip.put("bonusScore", bonus);
                }
                double total = r2(Js.toNumber(slip.get("difficultyScore"))
                        + Js.toNumber(slip.get("combinationScore"))
                        + Js.toNumber(slip.get("executionScore"))
                        + num(slip.get("bonusScore")));
                slip.put("total", total);
                if (total > 10) {
                    throw invalid(JsValues.string(edit.get("judgeRole")) + "'s total cannot exceed 10");
                }
                String field = FIELD_BY_ROLE.get(String.valueOf(slip.get("judgeRole")));
                if (field != null) {
                    marks.put(field, total);
                }
                touched = true;
            }
        }
        if (body.get("judgeScores") instanceof Map<?, ?> totals) {
            for (String field : JUDGE_FIELDS) {
                if (!totals.containsKey(field)) {
                    continue;
                }
                for (Object s : slips) {
                    if (field.equals(FIELD_BY_ROLE.get(String.valueOf(JsValues.get(s, "judgeRole"))))) {
                        throw invalid(
                                "Correct " + field + " through its slip, so the slip and the total stay the same");
                    }
                }
                marks.put(field, r2(bounded(totals.get(field), 10, field)));
                touched = true;
            }
        }
        if (body.containsKey("time")) {
            Object time = body.get("time");
            row.put("time", time == null ? null : Js.string(bounded(time, 600, "Time"))); // the String path casts it
            touched = true;
        }
        if (body.containsKey("deduction")) {
            row.put("deduction", r2(bounded(body.get("deduction"), 10, "Deduction")));
            touched = true;
        }
        if (body.containsKey("otherDeduction")) {
            row.put("otherDeduction", r2(bounded(body.get("otherDeduction"), 10, "Other deduction")));
            touched = true;
        }
        if (!touched) {
            throw invalid("Nothing to change");
        }

        // the same engine as competition day
        Map<String, Object> input = new LinkedHashMap<>(row);
        input.put("finalScore", 0);
        Map<String, Object> options = new LinkedHashMap<>();
        options.put("panelSize", JsValues.truthy(row.get("panelSize")) ? row.get("panelSize") : Js.UNDEFINED);
        Map<String, Object> computed = Scoring.calculateCompletePlayerScore(rulebooks.current(), input, options);
        for (String key :
                List.of("executionAverage", "baseScore", "baseScoreApplied", "toleranceUsed", "averageMarks")) {
            if (computed.containsKey(key) && !Js.isUndefined(computed.get(key))) {
                row.put(key, computed.get(key));
            }
        }
        row.put("finalScore", r3(computed.get("finalScore")));
        // shortcut: saveTracked does not run the schema validators; every value here is bounded first
        Document set = new Document("playerScores", hydrated.get("playerScores"))
                .append("updatedAt", Date.from(clock.instant())); // markModified('playerScores'), the pre-save hook
        compat.saveTracked(mongo.getDb(), MODEL, sheet, set, List.of());

        Map<String, Object> after = snapshot(row);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("scoreId", JsValues.string(sheet.get("_id")));
        extra.put("rowId", JsValues.string(row.get("_id")));
        extra.put("gender", sheet.get("gender"));
        extra.put("ageGroup", sheet.get("ageGroup"));
        extra.put("competitionType", sheet.get("competitionType"));
        corrections.record(
                actor,
                "score",
                Objects.requireNonNull(row.get("playerId")),
                "SCORE_CORRECTED",
                label(sheet, row),
                reason,
                before,
                after,
                null,
                false,
                sheet.get("competition"),
                extra);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scoreId", sheet.get("_id"));
        out.put("rowId", row.get("_id"));
        copyKey(row, "playerName", out, "playerName");
        copyKey(row, "apparatus", out, "apparatus");
        out.putAll(after);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("row", out);
        broadcasts.corrected(sheet, row);
        result.put("finals", finals(sheet));
        return result;
    }

    private static String label(Map<?, ?> sheet, Map<?, ?> row) {
        Object name = row.get("playerName");
        Object apparatus = row.get("apparatus");
        return (JsValues.truthy(name) ? JsValues.string(name) : "Athlete") + " — "
                + (JsValues.truthy(apparatus) ? JsValues.string(apparatus) : "") + " ("
                + JsValues.string(sheet.get("competitionType")) + ")";
    }

    /** {@code _afterCorrection(sheet, row)}: a Competition I change names the finals already finalized or started. */
    private Map<String, Object> finals(Document sheet) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!"competition_1".equals(RunningOrder.toCompetitionTypeSlug(sheet.get("competitionType")))) {
            out.put("recomputed", false);
            out.put("held", List.of());
            return out;
        }
        qualification.onCompetitionOneChange(sheet.get("competition"), sheet.get("gender"), sheet.get("ageGroup"));
        List<Map<String, Object>> held = new ArrayList<>();
        try {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("competition", sheet.get("competition"));
            filter.put("gender", sheet.get("gender"));
            filter.put(
                    "$or",
                    List.of(
                            new Document("finalizedAt", new Document("$ne", null)),
                            new Document("frozenAt", new Document("$ne", null))));
            for (Document f : compat.find(mongo.getDb(), "Qualification", filter, null)) {
                Map<String, Object> h = new LinkedHashMap<>();
                h.put("_id", f.get("_id"));
                copyKey(f, "competitionType", h, "competitionType");
                copyKey(f, "ageGroup", h, "ageGroup");
                copyKey(f, "apparatus", h, "apparatus");
                h.put("started", JsValues.truthy(f.get("frozenAt")));
                held.add(h);
            }
        } catch (RuntimeException e) {
            held = new ArrayList<>(); // Node: .catch(() => [])
        }
        out.put("recomputed", true);
        out.put("held", held);
        return out;
    }

    /** {@code unlockPlayer(actor, scoreId, playerId, body)}: the Scoring page's athlete unlock, with a reason. */
    public Map<String, Object> unlockPlayer(
            Corrections.Actor actor, String scoreId, String playerId, Map<String, Object> body) {
        String reason = Corrections.requireReason(body.get("reason"));
        if (!validId(scoreId) || !validId(playerId)) {
            throw invalid("Invalid score");
        }
        Document sheet = compat.findById(mongo.getDb(), MODEL, scoreId, null);
        if (sheet == null) {
            throw notFound("Score sheet");
        }
        String apparatus = body.get("apparatus") instanceof String s && !s.isEmpty() ? s : null;
        Map<?, ?> row = null;
        if (sheet.get("playerScores") instanceof List<?> rows) {
            for (Object o : rows) {
                if (o instanceof Map<?, ?> m
                        && playerId.equals(JsValues.string(m.get("playerId")))
                        && (apparatus == null || apparatus.equals(m.get("apparatus")))) {
                    row = m;
                    break;
                }
            }
        }
        if (row == null) {
            throw notFound("Score row");
        }
        Object rowApparatus = row.get("apparatus");
        locks.unlockAthlete(
                JsValues.string(sheet.get("_id")),
                playerId,
                rowApparatus instanceof String a ? a : null,
                ScoreLocks.actorId(actor.id()),
                null);

        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("scoreId", JsValues.string(sheet.get("_id")));
        extra.put("apparatus", JsValues.truthy(rowApparatus) ? rowApparatus : null);
        extra.put("gender", sheet.get("gender"));
        extra.put("ageGroup", sheet.get("ageGroup"));
        extra.put("competitionType", sheet.get("competitionType"));
        corrections.record(
                actor, "score", playerId, "SCORE_UNLOCKED", label(sheet, row), reason, sheet.get("competition"), extra);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("unlocked", true);
        out.put("playerId", playerId);
        out.put("apparatus", JsValues.truthy(rowApparatus) ? rowApparatus : null);
        return out;
    }
}
