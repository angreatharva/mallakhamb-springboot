package com.mallakhamb.modules.competition.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.CompetitionType;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * admin.service.js startAgeGroup and getAgeGroupStatus, scoring.service.js endAgeGroup: opening a category of a meet
 * for scoring (once per gender, age group and type, in one conditional write), and the meet's age groups.
 */
@Service
public class AgeGroupService {

    private static final String MODEL = "Competition";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;

    private final com.mallakhamb.realtime.api.RealtimePublisher publisher;

    public AgeGroupService(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            com.mallakhamb.realtime.api.RealtimePublisher publisher) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.publisher = publisher;
    }

    private static ApiException notFound(String what) {
        return ApiException.of(ErrorCode.NOT_FOUND, what + " not found", Map.of());
    }

    /** competitionRepository.findById(id): the live meet, else NotFoundError('Competition') (no id: none). */
    private Document competition(@Nullable Object competitionId) {
        if (competitionId == null) {
            throw notFound("Competition"); // findById(undefined) finds nothing
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", competitionId);
        Document found = compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, q), null);
        if (found == null) {
            throw notFound("Competition");
        }
        return found;
    }

    /**
     * startAgeGroup: the category must be one the meet runs (All ages in Competition II only); a second start of it
     * changes nothing and is refused.
     */
    public Map<String, Object> start(
            @Nullable Object competitionId,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            @Nullable Object competitionType) {
        Document competition = competition(competitionId);
        boolean exists = Eligibility.categoryAgeGroups(competition, gender).contains(ageGroup)
                && (!AgeGroup.ALL_AGES.wire().equals(ageGroup)
                        || CompetitionType.COMPETITION_2.wire().equals(competitionType));
        String category = JsValues.string(gender) + " " + JsValues.string(ageGroup);
        if (!exists) {
            // new NotFoundError(`Age group ... not found in competition`): NotFoundError adds its own " not found"
            throw notFound("Age group " + category + " not found in competition");
        }
        Map<String, Object> match = new LinkedHashMap<>();
        match.put("gender", gender);
        match.put("ageGroup", ageGroup);
        match.put("competitionType", competitionType);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", competitionId);
        filter.put("isDeleted", Map.of("$ne", true));
        filter.put("startedAgeGroups", Map.of("$not", Map.of("$elemMatch", match)));
        Map<String, Object> pushed = new LinkedHashMap<>(match);
        pushed.put("startedAt", new Date(clock.millis()));
        long modified = compat.updateOne(
                        mongo.getDb(), MODEL, filter, Map.of("$push", Map.of("startedAgeGroups", pushed)), false)
                .getModifiedCount();
        String what = JsValues.string(competitionType) + " for " + category;
        if (modified == 0) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, what + " has already been started", Map.of());
        }
        Map<String, Object> started = new LinkedHashMap<>();
        started.put("gender", gender);
        started.put("ageGroup", ageGroup);
        started.put("competitionType", competitionType);
        publisher.toRoom("competition_" + JsValues.string(competitionId), "age_group_started", started);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", true);
        out.put("message", what + " started successfully");
        return out;
    }

    /**
     * scoring.service.js endAgeGroup: finds the age group by a {@code name} the schema's rows do not have, so a meet's
     * age group is never found (F47). Only a row stored before the schema could carry one; its branch (marking the row
     * ended and locking the category's scores) waits for the scoring module.
     */
    public Map<String, Object> end(@Nullable Object competitionId, String ageGroup) {
        Document competition = competition(competitionId);
        Object groups = competition.get("ageGroups");
        boolean found =
                groups instanceof List<?> l && l.stream().anyMatch(g -> ageGroup.equals(JsValues.get(g, "name")));
        if (!found) {
            throw notFound("Age group");
        }
        throw new IllegalStateException("endAgeGroup on a legacy named age group waits for the scoring module (F47)");
    }

    /** getAgeGroupStatus: the meet's age groups as stored. */
    public Object status(@Nullable Object competitionId) {
        Object groups = competition(competitionId).get("ageGroups");
        return groups != null && JsValues.truthy(groups) ? groups : List.of();
    }
}
