package com.mallakhamb.realtime.socketio;

import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.realtime.api.Rooms;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * authorization.service.js {@code getJudgeDetails} and socket.manager.js {@code cacheJudgeAssignments}: a judge's
 * active seats read once at connect (HIGH-5), with the scoring rooms they open and the seat type in each room.
 */
final class JudgeSeats {

    /** One seat, as getJudgeDetails lists it. */
    record Seat(
            @Nullable Object gender,
            @Nullable Object ageGroup,
            List<?> competitionTypes,
            boolean hasApparatus,
            @Nullable Object apparatus,
            @Nullable Object judgeType) {}

    /** What the socket keeps: the rooms, the (last) seat type per room, every seat type per room, the judge. */
    record Cache(
            Set<String> roomIds,
            Map<String, @Nullable Object> judgeTypeByRoom,
            Map<String, Set<Object>> judgeTypesByRoom,
            @Nullable Object judgeType,
            @Nullable Object judgeName,
            List<Seat> seats) {

        static Cache none() {
            return new Cache(Set.of(), Map.of(), Map.of(), null, null, List.of());
        }
    }

    private final MongoTemplate mongo;
    private final MongooseCompat compat;

    JudgeSeats(MongoTemplate mongo, MongooseCompat compat) {
        this.mongo = mongo;
        this.compat = compat;
    }

    /** judge-assignment.util.js {@code loadAssignments(repo, accountId, competitionId)}: the active seats. */
    List<Document> assignments(Object accountId, @Nullable Object competitionId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("judgeAccount", accountId);
        q.put("isActive", Map.of("$ne", false));
        if (competitionId != null) {
            q.put("competition", competitionId);
        }
        return compat.find(mongo.getDb(), "Judge", compat.notDeleted("Judge", q), null);
    }

    /** {@code canJudgeScore(accountId, competitionId)}: a seat in the competition; a bad id is no. */
    boolean canScore(Object accountId, Object competitionId) {
        try {
            return !assignments(accountId, competitionId).isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** scoring-room.util.js {@code assignmentCompetitionTypes}: none listed means Competition I. */
    static List<?> types(List<?> competitionTypes) {
        return competitionTypes.isEmpty() ? List.of("competition_1") : competitionTypes;
    }

    /** {@code cacheJudgeAssignments(socket)}: null judge details give an empty cache. */
    Cache load(Object accountId) {
        Document account = compat.findOne(
                mongo.getDb(), "JudgeAccount", compat.notDeleted("JudgeAccount", Map.of("_id", accountId)), null);
        List<Document> docs = assignments(accountId, null);
        if (account == null && docs.isEmpty()) {
            return Cache.none();
        }
        Document primary = docs.isEmpty() ? new Document() : docs.get(0);
        Object primaryType = JsValues.truthy(primary.get("judgeType")) ? primary.get("judgeType") : null;
        List<Seat> seats = new ArrayList<>();
        if (docs.isEmpty()) {
            // getJudgeAssignments: no seats, the details themselves (no gender: no rooms)
            seats.add(new Seat(null, null, List.of(), true, null, primaryType));
        }
        for (Document a : docs) {
            seats.add(new Seat(
                    a.get("gender"),
                    a.get("ageGroup"),
                    a.get("competitionTypes") instanceof List<?> l ? l : List.of(),
                    a.containsKey("apparatus"),
                    a.get("apparatus"),
                    a.get("judgeType")));
        }
        Set<String> roomIds = new LinkedHashSet<>();
        Map<String, @Nullable Object> byRoom = new HashMap<>();
        Map<String, Set<Object>> allByRoom = new HashMap<>();
        for (Seat s : seats) {
            Object type = JsValues.truthy(s.judgeType()) ? s.judgeType() : primaryType;
            for (Object t : types(s.competitionTypes())) {
                for (String room : Rooms.scoringRoomIds(str(s.gender()), str(s.ageGroup()), str(t))) {
                    roomIds.add(room);
                    byRoom.put(room, type);
                    allByRoom.computeIfAbsent(room, k -> new LinkedHashSet<>()).add(String.valueOf(type));
                }
            }
        }
        return new Cache(roomIds, byRoom, allByRoom, primaryType, name(account), seats);
    }

    /** {@code account?.name || fullName(account) || ''}. */
    private static String name(@Nullable Document account) {
        if (account == null) {
            return "";
        }
        if (JsValues.truthy(account.get("name"))) {
            return JsValues.string(account.get("name"));
        }
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(account.get(k))) {
                parts.add(JsValues.string(account.get(k)));
            }
        }
        return String.join(" ", parts);
    }

    /** A value as Node's template literal reads it; absent stays null (Rooms writes "undefined" for a type). */
    static @Nullable String str(@Nullable Object v) {
        return v == null ? null : JsValues.string(v);
    }
}
