package com.mallakhamb.modules.team.application;

import com.mallakhamb.platform.cache.NodeCache;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.web.validation.Sanitize;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * team.service.js {@code TeamService}: a coach's teams (create, rename, describe, hide) and a team's detail and stats.
 * A team's detail ({@code team:<id>}) and a coach's list ({@code teams:coach:<id>:{}}) are cached for 5 minutes and
 * dropped on every write, as Node drops them. The socket events Node emits on a write ({@code TEAM_CREATED},
 * {@code TEAM_UPDATED}) wait for Stage 5.
 */
@Service
public class TeamService {

    /** user-projection.util.js SUBMITTED_TEAM_COACH_FIELD_LIST: {@code name} is composed. */
    static final List<String> COACH_FIELDS = List.of("_id", "firstName", "lastName", "isActive", "name");

    /** user-projection.util.js SUBMITTED_TEAM_PLAYER_FIELDS: no email, date of birth or password (minors). */
    static final List<String> PLAYER_FIELDS = List.of(
            "_id", "firstName", "lastName", "gender", "ageGroup", "isActive", "stateUnit", "registrationNumber");

    private static final int FIVE_MINUTES = 300;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final NodeCache cache;

    public TeamService(MongoTemplate mongo, MongooseCompat compat, NodeCache cache) {
        this.mongo = mongo;
        this.compat = compat;
        this.cache = cache;
    }

    private static ApiException notFound(Object teamId) {
        return ApiException.of(
                ErrorCode.NOT_FOUND, "Team with id '" + JsValues.string(teamId) + "' not found", Map.of());
    }

    private static ApiException rule(String message, Map<String, ?> details) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, details);
    }

    private static ApiException conflict() {
        return ApiException.of(ErrorCode.CONFLICT, "Team with this name already exists for this coach", Map.of());
    }

    /** sanitization.util.js {@code sanitizeTeamData}: {@code name} by sanitizeName, {@code description} by sanitizeText. */
    static Map<String, Object> sanitizeTeamData(Map<String, Object> data) {
        Map<String, Object> out = new LinkedHashMap<>(data);
        if (out.containsKey("name")) {
            out.put("name", Sanitize.name(out.get("name")));
        }
        if (out.containsKey("description")) {
            out.put("description", Sanitize.text(out.get("description")));
        }
        return out;
    }

    /** player-team.util.js {@code rosterFilter(teamId)}: the team's players by {@code team} or a level's team. */
    static Map<String, Object> rosterFilter(Object teamId) {
        Object id = teamId instanceof String s && ObjectId.isValid(s) ? new ObjectId(s) : teamId;
        return Map.of("$or", List.of(Map.of("team", id), Map.of("levelTeams.team", id)));
    }

    /** {@code createTeam(teamData, coachId)}: the new team, as Mongoose's {@code toObject()} gives it. */
    public Map<String, Object> createTeam(Map<String, Object> teamData, Object coachId) {
        Map<String, Object> data = sanitizeTeamData(teamData);
        Object name = data.get("name");
        if (!JsValues.truthy(name) || JsValues.string(name).trim().isEmpty()) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Team name is required", Map.of());
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("name", name);
        q.put("coach", coachId);
        q.put("isActive", true);
        if (compat.findOne(mongo.getDb(), "Team", q, null) != null) {
            throw conflict();
        }
        Map<String, Object> input = new LinkedHashMap<>(data);
        input.put("coach", coachId);
        input.put("isActive", true);
        Document team = compat.insertOne(mongo.getDb(), "Team", input);
        cache.deletePattern("teams:coach:" + JsValues.string(coachId) + ":*");
        cache.deletePattern("teams:*");
        return compat.toObject("Team", team);
    }

    /** {@code updateTeam(teamId, coachId, updates)}: the team after the update. */
    public @Nullable Document updateTeam(String teamId, Object coachId, Map<String, Object> updates) {
        Map<String, Object> data = sanitizeTeamData(updates);
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team == null || !JsValues.truthy(team.get("isActive"))) {
            throw notFound(teamId);
        }
        if (!JsValues.string(team.get("coach")).equals(JsValues.string(coachId))) {
            throw rule("You can only update your own teams", Map.of());
        }
        Object name = data.get("name");
        if (JsValues.truthy(name) && !java.util.Objects.equals(name, team.get("name"))) {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("name", name);
            q.put("coach", coachId);
            q.put("isActive", true);
            q.put("_id", Map.of("$ne", teamId));
            if (compat.findOne(mongo.getDb(), "Team", q, null) != null) {
                throw conflict();
            }
        }
        Map<String, Object> allowed = new LinkedHashMap<>(data);
        for (String k : List.of("_id", "coach", "isActive", "createdAt", "updatedAt")) {
            allowed.remove(k);
        }
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", teamId);
        Document updated = compat.findOneAndUpdate(mongo.getDb(), "Team", filter, Map.of("$set", allowed));
        cache.delete("team:" + teamId);
        cache.deletePattern("teams:coach:" + JsValues.string(coachId) + ":*");
        cache.deletePattern("teams:*");
        return updated;
    }

    /** {@code deleteTeam(teamId, coachId)}: hidden ({@code isActive: false}), refused while it has players. */
    public void deleteTeam(String teamId, Object coachId) {
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team == null || !JsValues.truthy(team.get("isActive"))) {
            throw notFound(teamId);
        }
        if (!JsValues.string(team.get("coach")).equals(JsValues.string(coachId))) {
            throw rule("You can only delete your own teams", Map.of());
        }
        int players = roster(teamId, null).size();
        if (players > 0) {
            throw rule("Cannot delete team with players. Remove all players first.", Map.of("playerCount", players));
        }
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", teamId);
        compat.findOneAndUpdate(mongo.getDb(), "Team", filter, Map.of("$set", Map.of("isActive", false)));
        cache.delete("team:" + teamId);
        cache.deletePattern("teams:coach:" + JsValues.string(coachId) + ":*");
        cache.deletePattern("teams:*");
    }

    /** {@code getTeamById(teamId)}: the team, its coach and roster narrowed (CRIT-4), cached 5 minutes. */
    public Object getTeamById(String teamId) {
        String key = "team:" + teamId;
        Object cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team != null) {
            compat.populate(mongo.getDb(), "Team", team, "coach");
        }
        if (team == null || !JsValues.truthy(team.get("isActive"))) {
            throw notFound(teamId);
        }
        List<Document> players = roster(teamId, String.join(" ", PLAYER_FIELDS));
        List<Object> narrowed = new ArrayList<>();
        for (Document p : players) {
            narrowed.add(projectFields(p, PLAYER_FIELDS));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", team.get("_id"));
        out.put("name", team.get("name"));
        out.put("coach", projectFields(team.get("coach"), COACH_FIELDS));
        out.put("players", narrowed);
        out.put("playerCount", players.size());
        putDefined(out, team, "description");
        putDefined(out, team, "isActive");
        putDefined(out, team, "createdAt");
        putDefined(out, team, "updatedAt");
        cache.set(key, out, FIVE_MINUTES);
        return out;
    }

    /** {@code getTeamsByCoach(coachId, {})}: the coach's active teams, cached 5 minutes. */
    public Object getTeamsByCoach(Object coachId) {
        String key = "teams:coach:" + JsValues.string(coachId) + ":{}";
        Object cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("coach", coachId);
        q.put("isActive", true);
        List<Document> teams = compat.find(mongo.getDb(), "Team", q, null);
        cache.set(key, teams, FIVE_MINUTES);
        return teams;
    }

    /** {@code getTeamStats(teamId)}: null for a team that is missing or hidden. */
    public @Nullable Map<String, Object> getTeamStats(String teamId) {
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team == null || !JsValues.truthy(team.get("isActive"))) {
            return null;
        }
        List<Document> roster = roster(teamId, null);
        Map<String, Object> byGender = new LinkedHashMap<>();
        double male = 0;
        double female = 0;
        Map<String, Object> ageGroups = new LinkedHashMap<>();
        for (Document p : roster) {
            String g = JsValues.truthy(p.get("gender"))
                    ? JsValues.string(p.get("gender")).toLowerCase(java.util.Locale.ROOT)
                    : "";
            if (g.equals("male")) {
                male++;
            }
            if (g.equals("female")) {
                female++;
            }
            String k = JsValues.truthy(p.get("ageGroup")) ? JsValues.string(p.get("ageGroup")) : "unknown";
            Object n = ageGroups.get(k);
            ageGroups.put(k, (n instanceof Double d ? d : 0d) + 1);
        }
        byGender.put("male", male);
        byGender.put("female", female);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("teamId", teamId);
        out.put("totalPlayers", (double) roster.size());
        out.put("byGender", byGender);
        out.put("ageGroups", ageGroups);
        return out;
    }

    /** player.repository.js {@code findByTeam(teamId)} / {@code find(rosterFilter(teamId), { select })}. */
    private List<Document> roster(String teamId, @Nullable String select) {
        return compat.find(mongo.getDb(), "Player", compat.notDeleted("Player", rosterFilter(teamId)), select);
    }

    private static void putDefined(Map<String, Object> out, Document from, String key) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    /** user-projection.util.js {@code projectFields(doc, allowedFields)}. */
    static @Nullable Object projectFields(@Nullable Object doc, List<String> fields) {
        if (!(doc instanceof Map<?, ?> source)) {
            return doc;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (String field : fields) {
            if (field.equals("name") && !source.containsKey("name")) {
                List<String> parts = new ArrayList<>();
                for (String k : List.of("firstName", "lastName")) {
                    if (JsValues.truthy(source.get(k))) {
                        parts.add(JsValues.string(source.get(k)));
                    }
                }
                String composed = String.join(" ", parts).trim();
                if (!composed.isEmpty()) {
                    out.put("name", composed);
                }
                continue;
            }
            if (source.containsKey(field)) {
                out.put(field, source.get(field));
            }
        }
        return out;
    }
}
