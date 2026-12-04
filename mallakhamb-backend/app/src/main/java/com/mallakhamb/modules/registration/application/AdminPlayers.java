package com.mallakhamb.modules.registration.application;

import com.mallakhamb.modules.identity.api.PlayerAccounts;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/** admin.service.js player management: the meet's entered athletes, one athlete's record, status and team. */
@Service
public class AdminPlayers {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final PlayerTeams playerTeams;

    public AdminPlayers(MongoTemplate mongo, MongooseCompat compat, PlayerTeams playerTeams) {
        this.mongo = mongo;
        this.compat = compat;
        this.playerTeams = playerTeams;
    }

    /** {@code convertToObjectId}: a 24-hex id as an ObjectId; shortcut: other shapes stay strings and match nothing. */
    private static Object oid(Object id) {
        return id instanceof String s && s.length() == 24 && ObjectId.isValid(s) ? new ObjectId(s) : id;
    }

    /**
     * {@code getAllPlayers} via competition.repository.js {@code findEnteredPlayers}: the meet's entries (active
     * registrations), filtered by the entry's category, team and the account's state, a page of them with the
     * athlete's and team's names, and the total, in one aggregate.
     */
    public Map<String, Object> entered(
            Object competitionId,
            @Nullable Object ageGroup,
            @Nullable Object gender,
            @Nullable Object team,
            @Nullable Boolean isActive,
            int page,
            int limit) {
        Document entryMatch = new Document();
        if (JsValues.truthy(ageGroup)) {
            entryMatch.put("entry.ageGroup", ageGroup);
        }
        if (JsValues.truthy(gender)) {
            entryMatch.put("entry.gender", gender);
        }
        if (JsValues.truthy(team)) {
            entryMatch.put("registration.team", oid(Objects.requireNonNull(team)));
        }
        List<Document> pipeline = new ArrayList<>();
        pipeline.add(new Document(
                "$match", new Document("_id", oid(competitionId)).append("isDeleted", new Document("$ne", true))));
        pipeline.add(new Document("$unwind", "$registeredTeams"));
        pipeline.add(new Document("$project", new Document("registration", "$registeredTeams")));
        pipeline.add(new Document("$match", new Document("registration.isActive", new Document("$ne", false))));
        pipeline.add(new Document("$unwind", "$registration.players"));
        pipeline.add(
                new Document("$project", new Document("registration", 1).append("entry", "$registration.players")));
        if (!entryMatch.isEmpty()) {
            pipeline.add(new Document("$match", entryMatch));
        }
        if (isActive != null) {
            pipeline.add(new Document("$lookup", lookup("players", "entry.player", "accountState", "isActive")));
            pipeline.add(new Document(
                    "$unwind", new Document("path", "$accountState").append("preserveNullAndEmptyArrays", true)));
            pipeline.add(new Document(
                    "$match",
                    new Document("accountState.isActive", isActive ? new Document("$ne", false) : (Object) false)));
        }
        Document projected = new Document("_id", "$entry.player")
                .append("firstName", "$player.firstName")
                .append("lastName", "$player.lastName")
                .append("gender", "$entry.gender")
                .append("ageGroup", "$entry.ageGroup")
                .append("apparatus", "$entry.apparatus")
                .append("stateUnit", "$player.stateUnit")
                .append("registrationNumber", "$player.registrationNumber")
                .append("team", new Document("_id", "$team._id").append("name", "$team.name"))
                .append("isSubmitted", "$registration.isSubmitted")
                .append("paymentStatus", "$registration.paymentStatus");
        List<Document> pageStages = List.of(
                new Document("$sort", new Document("entry.ageGroup", 1).append("entry.player", 1)),
                new Document("$skip", (page - 1) * limit),
                new Document("$limit", limit),
                new Document(
                        "$lookup",
                        lookup(
                                "players",
                                "entry.player",
                                "player",
                                "firstName",
                                "lastName",
                                "gender",
                                "stateUnit",
                                "registrationNumber")),
                new Document("$unwind", new Document("path", "$player").append("preserveNullAndEmptyArrays", true)),
                new Document("$lookup", lookup("teams", "registration.team", "team", "name")),
                new Document("$unwind", new Document("path", "$team").append("preserveNullAndEmptyArrays", true)),
                new Document("$project", projected));
        pipeline.add(new Document(
                "$facet", new Document("total", List.of(new Document("$count", "value"))).append("page", pageStages)));
        Document result = mongo.getDb()
                .getCollection(compat.model("Competition").collection())
                .aggregate(pipeline)
                .first();
        List<?> players = result != null && result.get("page") instanceof List<?> l ? l : List.of();
        int total = result != null
                        && result.get("total") instanceof List<?> t
                        && !t.isEmpty()
                        && JsValues.get(t.get(0), "value") instanceof Number n
                ? n.intValue()
                : 0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("players", players);
        out.put("total", total);
        out.put("page", page);
        out.put("pages", (int) Math.ceil((double) total / limit));
        return out;
    }

    private static Document lookup(String from, String localField, String as, String... fields) {
        Document project = new Document();
        for (String f : fields) {
            project.put(f, 1);
        }
        return new Document("from", from)
                .append("localField", localField)
                .append("foreignField", "_id")
                .append("as", as)
                .append("pipeline", List.of(new Document("$project", project)));
    }

    private @Nullable Document player(String playerId) {
        return compat.findOne(mongo.getDb(), "Player", compat.notDeleted("Player", Map.of("_id", playerId)), null);
    }

    /** {@code getPlayerDetails}: the athlete (team populated, credentials stripped), their scores, when they signed up. */
    public Map<String, Object> details(String playerId) {
        Document player = player(playerId);
        if (player == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Player not found", Map.of());
        }
        compat.populate(mongo.getDb(), "Player", player, "team");
        List<Document> scores = compat.find(
                mongo.getDb(),
                "Score",
                compat.notDeleted("Score", Map.of("playerScores.playerId", new ObjectId(playerId))),
                null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("player", PlayerAccounts.stripSensitiveFields(player));
        out.put("scores", scores);
        out.put("registrationDate", player.get("createdAt"));
        return out;
    }

    /**
     * {@code updatePlayerStatus}: Player has none of {@code status}, {@code statusUpdatedBy}, {@code statusUpdatedAt},
     * so the strict {@code $set} keeps only {@code updatedAt} (F48). PLAYER_STATUS_UPDATED went to the room of
     * {@code player.coach}, a path Player has not ({@code user_undefined}); not sent.
     */
    public Document setStatus(String playerId, Map<String, Object> set) {
        if (player(playerId) == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Player not found", Map.of());
        }
        return update(playerId, set);
    }

    private Document update(String playerId, Map<String, Object> set) {
        return Objects.requireNonNull(compat.findOneAndUpdate(
                mongo.getDb(), "Player", compat.notDeleted("Player", Map.of("_id", playerId)), Map.of("$set", set)));
    }

    /** JS {@code a !== b} on two lean documents' paths: an absent path is undefined, unlike a null one. */
    private static boolean differ(Map<String, ?> a, Map<String, ?> b, String path) {
        return a.containsKey(path) != b.containsKey(path) || !Objects.equals(a.get(path), b.get(path));
    }

    /**
     * {@code assignPlayerToTeam}: the athlete and the team must exist and agree on age group and gender (Team has
     * neither path, so a player with a gender never passes: F48), the athlete be on no other team, then {@code team}
     * is set ({@code assignedBy} / {@code assignedAt} dropped by the strict {@code $set}).
     */
    public Document assign(String playerId, Object teamId, Map<String, Object> set) {
        Document player = player(playerId);
        Document team = compat.findOne(mongo.getDb(), "Team", compat.notDeleted("Team", Map.of("_id", teamId)), null);
        if (player == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Player not found", Map.of());
        }
        if (team == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Team not found", Map.of());
        }
        if (differ(player, team, "ageGroup")) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION, "Player age group does not match team age group", Map.of());
        }
        if (differ(player, team, "gender")) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION, "Player gender does not match team gender", Map.of());
        }
        playerTeams.assertRosterAdd(player, teamId);
        return update(playerId, set);
    }
}
