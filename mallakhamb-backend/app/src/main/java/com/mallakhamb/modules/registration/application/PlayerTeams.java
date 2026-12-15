package com.mallakhamb.modules.registration.application;

import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.audit.AuditLogs;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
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
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * player-team.service.js: a player's team is final at each competition level ({@code levelTeams}). A squad entry
 * holds the player for the team at the meet's level when they have none there yet ({@code ensureForEntry}).
 */
@Service
public class PlayerTeams {

    private static final Logger log = LoggerFactory.getLogger(PlayerTeams.class);

    /** Who acts: an id and a type ('coach', 'admin', 'superadmin', 'player', 'system'). */
    public record Actor(@Nullable Object id, String type) {}

    /** {@code { created, player }}. */
    public record Result(boolean created, Document player) {}

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final AuditLogs audit;
    private final Notifications notifications;
    private final Clock clock;

    public PlayerTeams(
            MongoTemplate mongo, MongooseCompat compat, AuditLogs audit, Notifications notifications, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.audit = audit;
        this.notifications = notifications;
        this.clock = clock;
    }

    /** {@code idOf(value)}: a populated document's id, or the value, as a string. */
    static @Nullable String idOf(@Nullable Object value) {
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return id == null ? null : JsValues.string(id);
    }

    /** player-team.util.js levelLabel: 'dso' is DSO, the rest capitalised. */
    public static String levelLabel(@Nullable Object level) {
        String value = level == null ? "" : JsValues.string(level);
        if (value.equals("dso")) {
            return "DSO";
        }
        return value.isEmpty() ? "" : Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private static List<?> levelTeams(Map<String, ?> player) {
        return player.get("levelTeams") instanceof List<?> l ? l : List.of();
    }

    /** teamAtLevel(player, level). */
    public static @Nullable String teamAtLevel(Map<String, ?> player, @Nullable Object level) {
        for (Object e : levelTeams(player)) {
            if (java.util.Objects.equals(JsValues.get(e, "level"), level)) {
                return idOf(JsValues.get(e, "team"));
            }
        }
        return null;
    }

    /** standingAt(player, teamId, level): 'held', 'other', 'free' (on the team, no team there yet) or 'stranger'. */
    static String standingAt(Map<String, ?> player, Object teamId, @Nullable Object level) {
        String holder = teamAtLevel(player, level);
        String id = idOf(teamId);
        if (holder != null) {
            return holder.equals(id) ? "held" : "other";
        }
        boolean onTeam = id != null
                && (id.equals(idOf(player.get("team")))
                        || levelTeams(player).stream().anyMatch(e -> id.equals(idOf(JsValues.get(e, "team")))));
        return onTeam ? "free" : "stranger";
    }

    /** The player's name as these messages write it ({@code &#x27;} back to an apostrophe). */
    static String name(Map<String, ?> player) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(player.get(k))) {
                parts.add(JsValues.string(player.get(k)));
            }
        }
        return String.join(" ", parts).replaceAll("(?i)&#x27;", "'");
    }

    private @Nullable Document findById(String model, Object id) {
        return compat.findById(mongo.getDb(), model, id, null);
    }

    /** _teamName(teamId): the team's name, else 'another team'. */
    private String teamName(@Nullable Object teamId) {
        if (teamId == null) {
            return "another team";
        }
        Document team = compat.findById(mongo.getDb(), "Team", teamId, "name");
        return team != null && JsValues.truthy(team.get("name")) ? JsValues.string(team.get("name")) : "another team";
    }

    /**
     * assertRosterAdd(player, teamId): a player whose team, or a level's team, is another team is refused (409
     * ON_ANOTHER_TEAM), naming the first of them.
     */
    public void assertRosterAdd(Map<String, ?> player, Object teamId) {
        String id = idOf(teamId);
        List<String> others = new ArrayList<>();
        List<Object> refs = new ArrayList<>();
        refs.add(player.get("team"));
        levelTeams(player).forEach(e -> refs.add(JsValues.get(e, "team")));
        for (Object ref : refs) {
            String other = idOf(ref);
            if (other != null && !other.isEmpty() && !other.equals(id)) {
                others.add(other);
            }
        }
        if (others.isEmpty()) {
            return;
        }
        String teamName = teamName(others.get(0));
        Map<String, Object> team = new LinkedHashMap<>();
        team.put("_id", others.get(0));
        team.put("name", teamName);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", "ON_ANOTHER_TEAM");
        details.put("team", team);
        throw ApiException.of(
                ErrorCode.CONFLICT,
                name(player) + " is already with " + teamName
                        + ". A team can register them only at a level where they have no team yet, from that"
                        + " competition.",
                details);
    }

    /** holdsAnyLevel(player, teamId): is the player held at any level by this team? */
    public static boolean holdsAnyLevel(Map<String, ?> player, Object teamId) {
        String id = idOf(teamId);
        return levelTeams(player).stream().anyMatch(e -> java.util.Objects.equals(idOf(JsValues.get(e, "team")), id));
    }

    /** _heldElsewhere: 409, the team that holds the level named. */
    private ApiException heldElsewhere(Map<String, ?> player, Object level, @Nullable String holderId) {
        String teamName = teamName(holderId);
        Map<String, Object> team = new LinkedHashMap<>();
        team.put("_id", holderId);
        team.put("name", teamName);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", "TEAM_FINAL_AT_LEVEL");
        details.put("level", level);
        details.put("team", team);
        details.put("player", idOf(player));
        return ApiException.of(
                ErrorCode.CONFLICT,
                name(player) + " is registered with " + teamName + " for " + levelLabel(level)
                        + ". A player's team is final for each level; only the Super Admin can correct it.",
                details);
    }

    /**
     * ensureForEntry({ player, teamId, level, actor, via, claim }): a meet with no level holds nothing; a player the
     * team holds there passes; another team's is refused (409); a player not on the team is refused (422) unless
     * claimed; otherwise the level is set for this team.
     */
    public Result ensureForEntry(Object playerId, Object teamId, @Nullable Object level, Actor actor, String via) {
        return ensureForEntry(playerId, teamId, level, actor, via, false);
    }

    /** {@link #ensureForEntry(Object, Object, Object, Actor, String)} with {@code claim}: a stranger is taken on. */
    public Result ensureForEntry(
            Object playerId, Object teamId, @Nullable Object level, Actor actor, String via, boolean claim) {
        Document doc = findById("Player", playerId);
        if (doc == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Player not found", Map.of());
        }
        if (!JsValues.truthy(level)) {
            return new Result(false, doc);
        }
        String standing = standingAt(doc, teamId, level);
        if (standing.equals("held")) {
            return new Result(false, doc);
        }
        if (standing.equals("other")) {
            throw heldElsewhere(doc, java.util.Objects.requireNonNull(level), teamAtLevel(doc, level));
        }
        if (standing.equals("stranger") && !claim) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", "NOT_ON_TEAM");
            details.put("player", idOf(doc));
            throw ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, name(doc) + " is not on this team.", details);
        }
        return setTeamAtLevel(doc, teamId, java.util.Objects.requireNonNull(level), actor, via);
    }

    /**
     * setTeamAtLevel: one conditional push ({@code levelTeams.level} not yet there), the old single team filled when
     * empty; a lost race reads who won. A new hold is audited and, unless the player made it, told.
     */
    public Result setTeamAtLevel(Document doc, Object teamId, Object level, Actor actor, @Nullable String via) {
        String holder = teamAtLevel(doc, level);
        if (holder != null) {
            if (holder.equals(idOf(teamId))) {
                return new Result(false, doc);
            }
            throw heldElsewhere(doc, level, holder);
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("setAt", new Date(clock.millis()));
        entry.put("level", level);
        entry.put("team", teamId);
        entry.put("setBy", actor.id());
        entry.put("setByType", actor.type());
        entry.put("via", via);
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", doc.get("_id"));
        filter.put("levelTeams.level", Map.of("$ne", level));
        boolean created =
                compat.updateOne(mongo.getDb(), "Player", filter, Map.of("$push", Map.of("levelTeams", entry)), false)
                                .getModifiedCount()
                        > 0;
        if (created) {
            Map<String, Object> noTeam = new LinkedHashMap<>();
            noTeam.put("_id", doc.get("_id"));
            noTeam.put("team", null);
            Map<String, Object> set = new HashMap<>();
            set.put("team", teamId);
            compat.updateOne(mongo.getDb(), "Player", noTeam, Map.of("$set", set), false);
        }
        Object playerKey = java.util.Objects.requireNonNull(doc.get("_id"));
        Document fresh = java.util.Objects.requireNonNull(findById("Player", playerKey));
        if (!created) {
            String winner = teamAtLevel(fresh, level);
            if (java.util.Objects.equals(winner, idOf(teamId))) {
                return new Result(false, fresh);
            }
            throw heldElsewhere(fresh, level, winner);
        }
        auditSet(actor, playerKey, level, teamId, via);
        if (!actor.type().equals("player")) {
            notifySet(fresh, teamId, level);
        }
        return new Result(true, fresh);
    }

    /** _audit(actor, 'PLAYER_TEAM_SET', ...): not for the system, nor an actor with no id; never fails the write. */
    private void auditSet(Actor actor, Object playerId, Object level, Object teamId, @Nullable String via) {
        if (actor.id() == null || actor.type().equals("system")) {
            return;
        }
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("level", level);
            details.put("team", idOf(teamId));
            details.put("via", via);
            audit.logAction(new AuditLogs.Entry(
                    actor.id(), actor.type(), "PLAYER_TEAM_SET", "player", JsValues.string(playerId), details));
        } catch (RuntimeException e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Could not write the level-team audit log");
        }
    }

    /** _notify: the player, and the coach of each team they have at another level (once each). */
    private void notifySet(Document player, Object teamId, Object level) {
        try {
            List<Object> others = new ArrayList<>();
            Set<String> teamIds = new LinkedHashSet<>();
            for (Object e : levelTeams(player)) {
                String team = idOf(JsValues.get(e, "team"));
                if (!java.util.Objects.equals(JsValues.get(e, "level"), level)
                        && !java.util.Objects.equals(team, idOf(teamId))) {
                    others.add(e);
                    if (team != null) {
                        teamIds.add(team);
                    }
                }
            }
            Map<String, Document> teams = new HashMap<>();
            if (!teamIds.isEmpty()) {
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("_id", Map.of("$in", new ArrayList<>(teamIds)));
                for (Document t : compat.find(mongo.getDb(), "Team", q, "name coach")) {
                    teams.put(JsValues.string(t.get("_id")), t);
                }
            }
            List<Notifications.OtherCoach> coaches = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (Object e : others) {
                Document team = teams.get(idOf(JsValues.get(e, "team")));
                Object coachId = team == null ? null : team.get("coach");
                String key = coachId == null ? "" : JsValues.string(coachId);
                if (key.isEmpty() || !seen.add(key)) {
                    continue;
                }
                Document coach = findById("Coach", java.util.Objects.requireNonNull(coachId));
                if (coach != null) {
                    coaches.add(new Notifications.OtherCoach(
                            coach,
                            team != null && JsValues.truthy(team.get("name"))
                                    ? JsValues.string(team.get("name"))
                                    : "your team",
                            levelLabel(JsValues.get(e, "level"))));
                }
            }
            notifications.levelTeamSet(player, teamName(teamId), levelLabel(level), coaches);
        } catch (RuntimeException e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Could not notify about a level team");
        }
    }
}
