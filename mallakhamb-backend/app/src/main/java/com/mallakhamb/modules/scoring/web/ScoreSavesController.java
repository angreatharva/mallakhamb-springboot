package com.mallakhamb.modules.scoring.web;

import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.modules.scoring.application.PanelSeats;
import com.mallakhamb.modules.scoring.application.ScoreSaves;
import com.mallakhamb.platform.access.Capability;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.access.Requires;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.ApiController;
import com.mallakhamb.platform.web.ApiEnvelope;
import com.mallakhamb.platform.web.ApiRoutes;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * admin.controller.js {@code saveScores}, shared by the admin's, the Super Admin's, the judge's and the public
 * save routes: who is calling (the seat resolved for THIS payload's category), what they may do, then the save.
 */
@ApiController
class ScoreSavesController {

    private static final Logger log = LoggerFactory.getLogger(ScoreSavesController.class);

    /** judge-slip.util.js {@code PANEL_JUDGE_TYPES}. */
    private static final List<String> PANEL_JUDGE_TYPES =
            List.of("Senior Judge", "Judge 1", "Judge 2", "Judge 3", "Judge 4");

    /** judge-slip.util.js {@code JUDGE_ROLE_MAP}: the judgeScores field and the slip role of each panel seat. */
    private static final Map<String, List<String>> ROLE_MAP = Map.of(
            "Senior Judge", List.of("seniorJudge", "SR_JUDGE"),
            "Judge 1", List.of("judge1", "J1"),
            "Judge 2", List.of("judge2", "J2"),
            "Judge 3", List.of("judge3", "J3"),
            "Judge 4", List.of("judge4", "J4"));

    private final ScoreSaves saves;
    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;

    ScoreSavesController(ScoreSaves saves, MongoTemplate mongo, MongooseCompat compat, Clock clock) {
        this.saves = saves;
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
    }

    @PostMapping(ApiRoutes.ADMIN_SAVE_SCORES)
    @Requires(Capability.ADMIN)
    ResponseEntity<Object> adminSave(HttpServletRequest request) {
        return save(request);
    }

    @PostMapping(ApiRoutes.SUPER_ADMIN_SAVE_SCORES)
    @Requires(Capability.SUPERADMIN)
    ResponseEntity<Object> superSave(HttpServletRequest request) {
        return save(request);
    }

    @PostMapping(ApiRoutes.JUDGE_SAVE_SCORES)
    @Requires(Capability.JUDGE)
    ResponseEntity<Object> judgeSave(HttpServletRequest request) {
        return save(request);
    }

    @PostMapping(ApiRoutes.PUBLIC_SAVE_SCORE)
    @Requires(Capability.JUDGE_OR_ADMIN)
    ResponseEntity<Object> publicSave(HttpServletRequest request) {
        return save(request);
    }

    /** The handler's own refusal: Node's bare {@code { success: false, error: { message, code } }}. */
    private static ResponseEntity<Object> refuse(int status, String message, String code) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("message", message);
        error.put("code", code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", false);
        out.put("error", error);
        return ResponseEntity.status(status).body(out);
    }

    private Date now() {
        return Date.from(clock.instant());
    }

    private ResponseEntity<Object> save(HttpServletRequest request) {
        Principal p = Objects.requireNonNull(Principal.of(request));
        Map<String, Object> body = BodyParserFilter.bodyOf(request);
        Map<String, Object> scoreData = new LinkedHashMap<>(body);
        if (JsValues.truthy(scoreData.get("competitionType"))) {
            scoreData.put("competitionType", RunningOrder.toCompetitionTypeDisplay(scoreData.get("competitionType")));
        }

        Map<String, Object> seat = "judge".equals(p.userType())
                ? PanelSeats.resolve(
                        p.judgeAssignments(),
                        JsValues.or(scoreData.get("competition"), CompetitionScope.competitionId(request)),
                        scoreData.get("gender"),
                        scoreData.get("ageGroup"),
                        body.get("competitionType"),
                        body.get("apparatus"))
                : null;
        String seatType = seat != null && seat.get("judgeType") instanceof String s ? s : null;
        boolean isPanelJudge = seatType != null && PANEL_JUDGE_TYPES.contains(seatType);
        boolean isSeniorJudge = "Senior Judge".equals(seatType);
        boolean isScorer = "Scorer".equals(seatType);
        boolean isAdmin = "admin".equals(p.userType())
                || "superadmin".equals(p.userType())
                || "admin".equals(p.role())
                || "superadmin".equals(p.role());

        String effectiveJudgeType = null;
        if (isPanelJudge) {
            if (JsValues.truthy(body.get("overrideBySenior"))
                    && JsValues.truthy(body.get("judgeType"))
                    && !Objects.equals(body.get("judgeType"), seatType)) {
                return refuse(403, "A judge can only change their own score, not another judge's", "FORBIDDEN");
            }
            effectiveJudgeType = seatType;
        } else if (isAdmin && body.get("judgeType") instanceof String t && PANEL_JUDGE_TYPES.contains(t)) {
            effectiveJudgeType = t;
        }

        scoreData.put("markAbsent", false);
        if (Boolean.TRUE.equals(body.get("markAbsent"))) {
            if (!isSeniorJudge && !isScorer && !isAdmin) {
                return refuse(403, "Only the Senior Judge or the Scorer can mark an athlete absent", "FORBIDDEN");
            }
            if (!JsValues.truthy(body.get("playerId"))) {
                return refuse(400, "playerId is required to mark an athlete absent", "VALIDATION_ERROR");
            }
            scoreData.put("markAbsent", true);
            scoreData.put("isFinalSubmit", true);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("playerId", body.get("playerId"));
            putDefined(row, "playerName", body);
            putDefined(row, "apparatus", body);
            row.put("isAbsent", true);
            scoreData.put("playerScores", new ArrayList<>(List.of(row)));
            scoreData.remove("playerId");
            scoreData.remove("score");
            scoreData.remove("breakdown");
        }

        boolean singleSlip = JsValues.truthy(body.get("playerId"))
                && body.containsKey("score")
                && !JsValues.truthy(body.get("playerScores"));
        if (singleSlip && effectiveJudgeType == null) {
            return refuse(403, "Only a panel judge or an admin can submit a judge slip", "FORBIDDEN");
        }
        if (singleSlip) {
            String floor = executionFloorError(body.get("breakdown"));
            if (floor != null) {
                return refuse(400, floor, "VALIDATION_ERROR");
            }
            // the total must be the sum of the slip's own sections, in 0-10; an absent mark stores zeros
            String totalError = scoreData.get("markAbsent").equals(true)
                    ? null
                    : saves.slipTotalError(body.get("score"), body.get("breakdown"));
            if (totalError != null) {
                return refuse(400, totalError, "VALIDATION_ERROR");
            }
            scoreData.put("judgeType", effectiveJudgeType);
            scoreData.put(
                    "playerScores",
                    new ArrayList<>(List.of(slipRow(Objects.requireNonNull(effectiveJudgeType), body))));
        }

        if (JsValues.truthy(body.get("isFinalSubmit"))) {
            if (!isSeniorJudge && !isAdmin) {
                return refuse(403, "Only the Senior Judge can Final Submit and lock scores", "FORBIDDEN");
            }
            scoreData.put("isFinalSubmit", true);
            // the Senior Judge locks the stored marks, never the copy on their phone; an admin still writes marks
            scoreData.put("finalSubmitFromStored", isSeniorJudge && !isAdmin);
            if (JsValues.truthy(body.get("panelSize"))) {
                scoreData.put("panelSize", body.get("panelSize"));
            }
            if (scoreData.get("playerScores") instanceof List<?> rows) {
                List<Object> finalized = new ArrayList<>();
                for (Object o : rows) {
                    Map<String, Object> row = copy(o);
                    row.put("isFinalized", true);
                    row.put("finalizedAt", now());
                    finalized.add(row);
                }
                scoreData.put("playerScores", finalized);
            }
        }

        boolean markAbsent = Boolean.TRUE.equals(scoreData.get("markAbsent"));
        scoreData.put("allowFinalizedEdit", isAdmin || (isScorer && !markAbsent));

        if (isAdmin
                && Boolean.TRUE.equals(body.get("isLocked"))
                && scoreData.get("playerScores") instanceof List<?> rows) {
            List<Object> out = new ArrayList<>();
            for (Object o : rows) {
                if (hasMarks(o)) {
                    Map<String, Object> row = copy(o);
                    row.put("isFinalized", true);
                    row.put("finalizedAt", JsValues.truthy(row.get("finalizedAt")) ? row.get("finalizedAt") : now());
                    out.add(row);
                } else {
                    out.add(o);
                }
            }
            scoreData.put("playerScores", out);
        }

        scoreData.put("scorerTimeOnly", isScorer && !isAdmin && !markAbsent);
        scoreData.put(
                "countSlipEdit", isPanelJudge && !isAdmin && singleSlip && !JsValues.truthy(body.get("isFinalSubmit")));

        Object competitionId = JsValues.or(
                CompetitionScope.competitionId(request),
                scoreData.get("competition"),
                CompetitionScope.fromRequest(request));
        if (!JsValues.truthy(competitionId)) {
            return refuse(400, "Competition ID is required", "VALIDATION_ERROR");
        }

        if (singleSlip) {
            Map<String, Object> slip = firstSlip(scoreData.get("playerScores"));
            Object author = slipAuthor(
                    p,
                    isPanelJudge && Objects.equals(effectiveJudgeType, seatType),
                    Objects.requireNonNull(competitionId),
                    scoreData.get("gender"),
                    scoreData.get("ageGroup"),
                    body.get("apparatus"),
                    slip == null ? null : slip.get("judgeRole"));
            if (slip != null && author != null) {
                slip.put("judgeAccountId", author);
                slip.put("attribution", "recorded");
            }
        }

        scoreData.put("competitionId", competitionId);
        return ResponseEntity.ok(ApiEnvelope.ok(saves.save(scoreData)));
    }

    private static void putDefined(Map<String, Object> row, String key, Map<String, Object> from) {
        if (from.containsKey(key)) {
            row.put(key, from.get(key));
        }
    }

    private static Map<String, Object> copy(@Nullable Object v) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (v instanceof Map<?, ?> m) {
            m.forEach((k, x) -> out.put(String.valueOf(k), x));
        }
        return out;
    }

    private static boolean hasMarks(@Nullable Object row) {
        if (JsValues.get(row, "judgeScores") instanceof Map<?, ?> marks) {
            for (Object v : marks.values()) {
                if (com.mallakhamb.engines.js.Js.toNumber(v) > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Map<String, Object> firstSlip(@Nullable Object rows) {
        if (rows instanceof List<?> l
                && !l.isEmpty()
                && JsValues.get(l.get(0), "judgeSlips") instanceof List<?> slips
                && !slips.isEmpty()
                && slips.get(0) instanceof Map<?, ?> slip) {
            return (Map<String, Object>) slip;
        }
        return null;
    }

    /** cop-rules.js {@code validateExecutionFloor(breakdown)}: 0.10 at least, on a judge's own slip. */
    static @Nullable String executionFloorError(@Nullable Object breakdown) {
        Object raw = JsValues.get(breakdown, "execution");
        double execution = com.mallakhamb.engines.js.Js.toNumber(raw == null ? 0 : raw);
        if (!Double.isFinite(execution) || Math.round(execution * 100) < 10) {
            return "Execution must be at least 0.10";
        }
        return null;
    }

    /** judge-slip.util.js {@code buildJudgeSlipPlayerScore}. */
    private Map<String, Object> slipRow(String judgeType, Map<String, Object> body) {
        List<String> mapping = ROLE_MAP.getOrDefault(judgeType, List.of("judge1", "J1"));
        Object breakdown = JsValues.truthy(body.get("breakdown")) ? body.get("breakdown") : new LinkedHashMap<>();
        Object bonus = JsValues.get(breakdown, "bonus");
        if (bonus == null) {
            bonus = JsValues.get(breakdown, "originality");
        }
        Map<String, Object> row = new LinkedHashMap<>();
        putDefined(row, "playerId", body);
        putDefined(row, "playerName", body);
        row.put("apparatus", JsValues.truthy(body.get("apparatus")) ? body.get("apparatus") : "Pole Mallakhamb");
        Map<String, Object> marks = new LinkedHashMap<>();
        marks.put(mapping.get(0), body.get("score"));
        row.put("judgeScores", marks);
        row.put("breakdown", breakdown);
        Map<String, Object> slip = new LinkedHashMap<>();
        slip.put("judgeRole", mapping.get(1));
        slip.put("difficultyScore", orZero(JsValues.get(JsValues.get(breakdown, "difficulty"), "total")));
        slip.put("combinationScore", orZero(JsValues.get(JsValues.get(breakdown, "combination"), "total")));
        slip.put("executionScore", orZero(JsValues.get(breakdown, "execution")));
        slip.put("bonusScore", bonus instanceof Number n && n.doubleValue() == 0.2 ? 0.2 : 0);
        slip.put("total", body.get("score"));
        slip.put("breakdown", breakdown);
        slip.put("submittedAt", now());
        slip.put("isChiefPrefilled", "Senior Judge".equals(judgeType));
        row.put("judgeSlips", new ArrayList<>(List.of(slip)));
        return row;
    }

    private static @Nullable Object orZero(@Nullable Object v) {
        return JsValues.truthy(v) ? v : 0;
    }

    /** {@code slipAuthorFor}: the caller on their own slip, otherwise whoever holds the seat; never fails the save. */
    private @Nullable Object slipAuthor(
            Principal p,
            boolean ownSlip,
            Object competitionId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object apparatus,
            @Nullable Object judgeRole) {
        if (ownSlip && p.id() != null) {
            return p.id();
        }
        String judgeType = switch (String.valueOf(judgeRole)) {
            case "SR_JUDGE" -> "Senior Judge";
            case "J1" -> "Judge 1";
            case "J2" -> "Judge 2";
            case "J3" -> "Judge 3";
            case "J4" -> "Judge 4";
            default -> null;
        };
        try {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("competition", competitionId);
            q.put("gender", gender);
            q.put("ageGroup", ageGroup);
            List<Document> seats = compat.find(mongo.getDb(), "Judge", compat.notDeleted("Judge", q), null);
            if (judgeType == null) {
                return null;
            }
            Map<String, String> index = new LinkedHashMap<>();
            for (Document s : seats) {
                String account = idOf(s.get("judgeAccount"));
                if (!account.isEmpty()) {
                    index.put(
                            seatKey(
                                    s.get("competition"),
                                    s.get("gender"),
                                    s.get("ageGroup"),
                                    s.get("apparatus"),
                                    s.get("judgeType")),
                            account);
                }
            }
            String exact = index.get(seatKey(competitionId, gender, ageGroup, apparatus, judgeType));
            return exact != null ? exact : index.get(seatKey(competitionId, gender, ageGroup, null, judgeType));
        } catch (RuntimeException e) {
            log.warn("Could not resolve the author of a judge slip");
            return null;
        }
    }

    /** slip-attribution.util.js {@code idOf}. */
    private static String idOf(@Nullable Object v) {
        Object id = JsValues.get(v, "_id");
        if (JsValues.truthy(id)) {
            return JsValues.string(id);
        }
        return JsValues.truthy(v) ? JsValues.string(v) : "";
    }

    /** slip-attribution.util.js {@code seatKey}. */
    private static String seatKey(
            @Nullable Object competition,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object apparatus,
            @Nullable Object judgeType) {
        String app = JsValues.truthy(apparatus) ? Ranking.apparatusKey(apparatus) : "*";
        return String.join(
                "|",
                idOf(competition),
                JsValues.truthy(gender) ? JsValues.string(gender) : "",
                JsValues.truthy(ageGroup) ? JsValues.string(ageGroup) : "",
                app,
                JsValues.truthy(judgeType) ? JsValues.string(judgeType) : "");
    }
}
