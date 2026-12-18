package com.mallakhamb.modules.results.application;

import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.modules.qualification.application.QualificationRecompute;
import com.mallakhamb.modules.scoring.application.ScoreReads;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.NotFoundException;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/** tie-break-draw.service.js: record and clear the drawn order of a tie the cascade could not break (COP 1.12.4). */
@Service
public class TieBreakDraws {

    private static final String MODEL = "TieBreakDraw";

    /** The category and apparatus a draw belongs to: tie-break-draw.controller.js {@code standingFrom(req)}. */
    public record Standing(
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType,
            @Nullable Object apparatus) {}

    /** tie-break-draw.controller.js {@code actorFrom(req)}. */
    public record Actor(
            @Nullable Object id,
            @Nullable Object name,
            @Nullable Object role) {}

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final ScoreReads scores;
    private final QualificationRecompute qualification;
    private final Clock clock;

    public TieBreakDraws(
            MongoTemplate mongo,
            MongooseCompat compat,
            ScoreReads scores,
            QualificationRecompute qualification,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.scores = scores;
        this.qualification = qualification;
        this.clock = clock;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    /** tie-breaker.util.js {@code tieGroupKey(ids)}: the ids sorted (UTF-16 order) and joined by commas. */
    static String tieGroupKey(List<String> ids) {
        return String.join(",", ids.stream().sorted().toList());
    }

    /** {@code buildIdentity(competitionId, standing, groupKey)}. */
    private static Map<String, Object> identity(@Nullable Object competitionId, Standing s, String groupKey) {
        if (!JsValues.truthy(competitionId)) {
            throw invalid("Competition is required");
        }
        if (!JsValues.truthy(s.gender())
                || !JsValues.truthy(s.ageGroup())
                || !JsValues.truthy(s.competitionType())
                || !JsValues.truthy(s.apparatus())) {
            throw invalid("gender, ageGroup, competitionType and apparatus are all required");
        }
        Map<String, Object> id = new LinkedHashMap<>();
        id.put("competition", competitionId);
        id.put("gender", s.gender());
        id.put("ageGroup", s.ageGroup());
        id.put("competitionType", RunningOrder.toCompetitionTypeSlug(s.competitionType()));
        id.put("apparatus", Ranking.apparatusKey(s.apparatus()));
        id.put("groupKey", groupKey);
        return id;
    }

    /** {@code standingRows(competitionId, standing)}: the standing's rows of this apparatus, ranked. */
    private List<Map<?, ?>> standingRows(@Nullable Object competitionId, Standing s) {
        String key = Ranking.apparatusKey(s.apparatus());
        List<Map<?, ?>> rows = new ArrayList<>();
        for (Map<String, Object> player :
                scores.individualScores(competitionId, s.ageGroup(), s.gender(), s.competitionType(), s.apparatus())) {
            for (Object row : player.get("scores") instanceof List<?> l ? l : List.of()) {
                Map<?, ?> r = (Map<?, ?>) row;
                if (Ranking.apparatusKey(r.get("apparatus")).equals(key)) {
                    rows.add(r);
                }
            }
        }
        return rows;
    }

    /** {@code recordDraw(competitionId, standing, order, actor, { notes })}: the stored draw. */
    public @Nullable Document record(
            @Nullable Object competitionId, Standing s, @Nullable Object order, Actor actor, @Nullable Object notes) {
        List<String> ids = new ArrayList<>();
        for (Object o : order instanceof List<?> l ? l : List.of()) {
            ids.add(JsValues.string(o));
        }
        if (ids.size() < 2) {
            throw invalid("A lucky draw needs at least two athletes");
        }
        if (new HashSet<>(ids).size() != ids.size()) {
            throw invalid("An athlete appears more than once in the draw");
        }
        String groupKey = tieGroupKey(ids);
        Map<String, Object> identity = identity(competitionId, s, groupKey);
        List<Map<?, ?>> group = new ArrayList<>();
        for (Map<?, ?> row : standingRows(competitionId, s)) {
            if (groupKey.equals(Js.get(row.get("tieBreakInfo"), "tieGroupKey"))) {
                group.add(row);
            }
        }
        boolean drawable = group.size() == ids.size()
                && group.stream().allMatch(row -> {
                    Object info = row.get("tieBreakInfo");
                    return Js.truthy(Js.get(info, "awaitingLuckyDraw")) || "lucky_draw".equals(Js.get(info, "method"));
                });
        if (!drawable) {
            throw invalid("These athletes are not a tie that awaits a lucky draw in this standing. Refresh the results"
                    + " and try again.");
        }
        double tied = Js.toNumber(group.get(0).get("finalScore"));
        String note = JsValues.truthy(notes) ? JsValues.string(notes) : "";
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("order", ids);
        set.put("tiedScore", Double.isNaN(tied) || tied == 0 ? 0 : tied);
        set.put("notes", note.length() > 500 ? note.substring(0, 500) : note);
        set.put("recordedBy", JsValues.truthy(actor.id()) ? actor.id() : null);
        set.put("recordedByName", JsValues.truthy(actor.name()) ? actor.name() : "");
        set.put("recordedByRole", JsValues.truthy(actor.role()) ? actor.role() : "");
        set.put("recordedAt", Date.from(clock.instant()));
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("$set", set);
        update.put("$setOnInsert", identity);
        Document draw = compat.findOneAndUpsert(mongo.getDb(), MODEL, identity, update);
        afterDraw(competitionId, identity);
        return draw;
    }

    /** {@code clearDraw(competitionId, standing, groupKey, actor)}: 404 when no draw is stored for the group. */
    public void clear(@Nullable Object competitionId, Standing s, @Nullable Object groupKey) {
        String text = JsValues.truthy(groupKey) ? JsValues.string(groupKey) : "";
        List<String> ids =
                Arrays.stream(text.split(",", -1)).filter(x -> !x.isEmpty()).toList();
        String key = tieGroupKey(ids);
        if (key.isEmpty()) {
            throw invalid("groupKey is required");
        }
        Map<String, Object> identity = identity(competitionId, s, key);
        if (compat.deleteOne(mongo.getDb(), MODEL, identity) == 0) {
            throw new NotFoundException(MessageKey.NOT_FOUND_6350C6, "Lucky draw for this group");
        }
        afterDraw(competitionId, identity);
    }

    /** {@code _afterDraw}: a Competition I draw can change who qualifies for a final. */
    private void afterDraw(@Nullable Object competitionId, Map<String, Object> identity) {
        if ("competition_1".equals(identity.get("competitionType"))) {
            qualification.onCompetitionOneChange(competitionId, identity.get("gender"), identity.get("ageGroup"));
        }
    }
}
