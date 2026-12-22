package com.mallakhamb.modules.team.application;

import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.modules.registration.api.RosterRules;
import com.mallakhamb.platform.cache.NodeCache;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * Who is on a team: player.service.js {@code getPlayerTeam}, {@code getAvailableTeams}, {@code joinTeam} (the
 * athlete's side) and team.service.js {@code addPlayer}, {@code removePlayer} (the coach's).
 */
@Service
public class TeamMembership {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final NodeCache cache;
    private final TeamService teams;
    private final RosterRules roster;
    private final Notifications notifications;

    public TeamMembership(
            MongoTemplate mongo,
            MongooseCompat compat,
            NodeCache cache,
            TeamService teams,
            RosterRules roster,
            Notifications notifications) {
        this.mongo = mongo;
        this.compat = compat;
        this.cache = cache;
        this.teams = teams;
        this.roster = roster;
        this.notifications = notifications;
    }

    /** BaseRepository {@code findById}: not deleted, lean. */
    private @Nullable Document byId(String model, Object id) {
        return compat.findOne(mongo.getDb(), model, compat.notDeleted(model, Map.of("_id", id)), null);
    }

    private static ApiException notFound(String what) {
        return ApiException.of(ErrorCode.NOT_FOUND, what + " not found", Map.of());
    }

    /** NotFoundError(resource, id). */
    private static ApiException notFound(String what, Object id) {
        return ApiException.of(
                ErrorCode.NOT_FOUND, what + " with id '" + JsValues.string(id) + "' not found", Map.of());
    }

    private static ApiException rule(String message, Map<String, ?> details) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, details);
    }

    private @Nullable Object levelOf(@Nullable Object competitionId) {
        if (!JsValues.truthy(competitionId)) {
            return null;
        }
        Document meet = compat.findOne(
                mongo.getDb(),
                "Competition",
                compat.notDeleted("Competition", Map.of("_id", Objects.requireNonNull(competitionId))),
                "level");
        return meet == null ? null : meet.get("level");
    }

    /**
     * {@code getPlayerTeam(playerId, competitionId)}: the team holding the player at the meet's level when it is not
     * their own team, else their own team (populated), else null.
     */
    public Map<String, Object> playerTeam(Object playerId, @Nullable Object competitionId) {
        Document player = byId("Player", playerId);
        if (player == null) {
            throw notFound("Player");
        }
        compat.populate(mongo.getDb(), "Player", player, "team");
        Object level = levelOf(competitionId);
        String atLevel = JsValues.truthy(level) ? RosterRules.teamAtLevel(player, level) : null;
        Object own = player.get("team");
        Object ownId = own instanceof Map<?, ?> m && JsValues.truthy(m.get("_id")) ? m.get("_id") : own;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("competitionId", competitionId);
        if (atLevel != null && !atLevel.equals(JsValues.truthy(ownId) ? JsValues.string(ownId) : "")) {
            out.put("team", byId("Team", atLevel));
        } else {
            out.put("team", JsValues.truthy(own) ? own : null);
        }
        return out;
    }

    /**
     * {@code getAvailableTeams(competitionId, { level })}: the active teams, newest first, 50 at most, coach
     * populated; with a level only those with an active entry in a meet at that level.
     */
    public List<Document> availableTeams(@Nullable String level) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("isActive", true);
        if (level != null && !level.isEmpty()) {
            Set<String> teamIds = new LinkedHashSet<>();
            for (Document meet : compat.find(
                    mongo.getDb(),
                    "Competition",
                    compat.notDeleted("Competition", Map.of("level", level)),
                    "registeredTeams.team registeredTeams.isActive")) {
                for (Object e : meet.get("registeredTeams") instanceof List<?> l ? l : List.of()) {
                    Object team = JsValues.get(e, "team");
                    if (!Boolean.FALSE.equals(JsValues.get(e, "isActive")) && JsValues.truthy(team)) {
                        teamIds.add(JsValues.string(team));
                    }
                }
            }
            criteria.put("_id", Map.of("$in", new ArrayList<>(teamIds)));
        }
        List<Document> found = compat.find(
                mongo.getDb(), "Team", compat.notDeleted("Team", criteria), null, new Document("createdAt", -1), 0, 50);
        compat.populate(mongo.getDb(), "Team", found, "coach");
        return found;
    }

    /**
     * {@code joinTeam(playerId, teamId, competitionId, { level })}: with a level (given, else the meet's) the team
     * becomes the player's there, finally; without one only while no other team has them. {@code token} is always
     * null: Node calls {@code authenticationService.generateToken}, which does not exist, and drops the TypeError.
     */
    public Map<String, Object> join(
            Object playerId, Object teamId, @Nullable Object competitionId, @Nullable Object level) {
        Document player = byId("Player", playerId);
        if (player == null) {
            throw notFound("Player");
        }
        Document team = byId("Team", teamId);
        if (team == null) {
            throw notFound("Team");
        }
        Object joinLevel = JsValues.truthy(level) ? level : null;
        if (joinLevel == null && JsValues.truthy(competitionId)) {
            Object meetLevel = levelOf(competitionId);
            joinLevel = JsValues.truthy(meetLevel) ? meetLevel : null;
        }
        Document updated;
        if (joinLevel != null) {
            updated = roster.setTeamAtLevel(player, teamId, joinLevel, playerId, "player", "join-team");
        } else {
            roster.assertRosterAdd(player, teamId);
            updated = Objects.requireNonNull(compat.findOneAndUpdate(
                    mongo.getDb(),
                    "Player",
                    compat.notDeleted("Player", Map.of("_id", playerId)),
                    Map.of("$set", Map.of("team", teamId))));
        }
        Object oldTeam = player.get("team");
        boolean noEmail = "none".equals(JsValues.truthy(player.get("emailType")) ? player.get("emailType") : "self");
        if (noEmail
                && JsValues.truthy(team.get("coach"))
                && !(JsValues.truthy(oldTeam) ? JsValues.string(oldTeam) : "").equals(JsValues.string(teamId))) {
            Document coach = byId("Coach", Objects.requireNonNull(team.get("coach")));
            if (coach != null) {
                notifications.coachPlayerId(
                        coach,
                        updated,
                        false,
                        JsValues.truthy(team.get("name")) ? JsValues.string(team.get("name")) : "");
            }
        }
        Map<String, Object> teamCard = new LinkedHashMap<>();
        teamCard.put("id", teamId);
        putIfPresent(teamCard, "name", team);
        putIfPresent(teamCard, "description", team);
        Map<String, Object> playerCard = new LinkedHashMap<>();
        playerCard.put("id", updated.get("_id"));
        putIfPresent(playerCard, "firstName", updated);
        putIfPresent(playerCard, "lastName", updated);
        putIfPresent(playerCard, "email", updated);
        playerCard.put("team", JsValues.truthy(updated.get("team")) ? updated.get("team") : teamId);
        playerCard.put(
                "levelTeams", JsValues.truthy(updated.get("levelTeams")) ? updated.get("levelTeams") : List.of());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", null);
        out.put("team", teamCard);
        out.put("player", playerCard);
        return out;
    }

    private static void putIfPresent(Map<String, Object> out, String key, Map<String, ?> from) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    /** The team (active, the coach's own) for a roster change, else 404 / 422. */
    private Document ownTeam(String teamId, Object coachId, String refusal) {
        Document team = byId("Team", teamId);
        if (team == null || !JsValues.truthy(team.get("isActive"))) {
            throw notFound("Team", teamId);
        }
        if (!JsValues.string(team.get("coach")).equals(JsValues.string(coachId))) {
            throw rule(refusal, Map.of());
        }
        return team;
    }

    private void dropCaches(String teamId, Object coachId) {
        cache.delete("team:" + teamId);
        cache.delete("team:" + teamId + ":roster");
        cache.deletePattern("teams:coach:" + JsValues.string(coachId) + ":*");
        cache.deletePattern("teams:*");
    }

    /** Player.findByIdAndUpdate(playerId, { team }): the model directly, so no isDeleted filter. */
    private void setTeam(String playerId, @Nullable Object team) {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("team", team);
        compat.findOneAndUpdate(mongo.getDb(), "Player", Map.of("_id", playerId), Map.of("$set", set));
    }

    private static boolean onTeam(Map<String, ?> player, String teamId) {
        return JsValues.truthy(player.get("team"))
                && JsValues.string(player.get("team")).equals(teamId);
    }

    /**
     * team.service.js {@code addPlayer(teamId, playerId, coachId)}: an active player on no other team (at no level
     * either) joins the coach's active team; one already on it gets the team document back as stored.
     */
    public Object addPlayer(String teamId, String playerId, Object coachId) {
        Document team = ownTeam(teamId, coachId, "You can only add players to your own teams");
        Document player = byId("Player", playerId);
        if (player == null || !JsValues.truthy(player.get("isActive"))) {
            throw notFound("Player", playerId);
        }
        if (JsValues.truthy(player.get("team")) && !onTeam(player, teamId)) {
            throw rule(
                    "Player is already on another team. Remove from current team first.",
                    Map.of("currentTeam", Objects.requireNonNull(player.get("team"))));
        }
        roster.assertRosterAdd(player, teamId);
        if (onTeam(player, teamId)) {
            return team;
        }
        setTeam(playerId, teamId);
        dropCaches(teamId, coachId);
        teams.notifyCoach(coachId, "team_player_added", roster(teamId, playerId));
        return teams.getTeamById(teamId);
    }

    /**
     * team.service.js {@code removePlayer(teamId, playerId, coachId)}: off the coach's active team, unless the team
     * holds the player at a level (only the Super Admin corrects that).
     */
    public Object removePlayer(String teamId, String playerId, Object coachId) {
        ownTeam(teamId, coachId, "You can only remove players from your own teams");
        Document player = byId("Player", playerId);
        if (player == null) {
            throw notFound("Player", playerId);
        }
        if (!onTeam(player, teamId)) {
            throw rule("Player is not on this team", Map.of());
        }
        if (RosterRules.holdsAnyLevel(player, teamId)) {
            throw rule(
                    "This player's team is final for a level they are registered at. Only the Super Admin can change"
                            + " it.",
                    Map.of());
        }
        Document fresh = compat.findOne(mongo.getDb(), "Player", Map.of("_id", playerId), "team");
        if (fresh != null && onTeam(fresh, teamId)) {
            setTeam(playerId, null);
        }
        dropCaches(teamId, coachId);
        teams.notifyCoach(coachId, "team_player_removed", roster(teamId, playerId));
        return teams.getTeamById(teamId);
    }

    private static Map<String, Object> roster(String teamId, String playerId) {
        Map<String, Object> p = new java.util.LinkedHashMap<>();
        p.put("teamId", teamId);
        p.put("playerId", playerId);
        return p;
    }
}
