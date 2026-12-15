package com.mallakhamb.modules.registration.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.vocabulary.CompetitionLevel;
import com.mallakhamb.modules.registration.api.RosterRules;
import com.mallakhamb.platform.access.CompetitionLock;
import com.mallakhamb.platform.audit.AuditLogs;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.model.UpdateOptions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * player-team-admin.service.js {@code detail} and {@code removeEntries}: the Super Admin's look at a player's team at
 * each level (their squad entries, open conflicts), and taking them out of their current team's squads at a level in
 * every meet still open, the step before a correction.
 */
@Service
public class PlayerTeamsAdmin {

    private static final Logger log = LoggerFactory.getLogger(PlayerTeamsAdmin.class);

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final AuditLogs audit;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public PlayerTeamsAdmin(
            MongoTemplate mongo, MongooseCompat compat, AuditLogs audit, RulebookRegistry rulebooks, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.audit = audit;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    /** {@code idOf(value)}: the id (or the document's id) as a string, or null. */
    private static @Nullable String idOf(@Nullable Object value) {
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return id == null ? null : JsValues.string(id);
    }

    /** {@code nameOf(p)}: first and last name, with the stored HTML apostrophe entity read as an apostrophe. */
    private static String nameOf(Map<String, ?> p) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(p.get(k))) {
                parts.add(JsValues.string(p.get(k)));
            }
        }
        return String.join(" ", parts).replaceAll("(?i)&#x27;", "'");
    }

    /** player-team.util.js {@code levelLabel}: 'DSO', else the level capitalised. */
    private static String levelLabel(String level) {
        return "dso".equals(level)
                ? "DSO"
                : level.isEmpty() ? "" : Character.toUpperCase(level.charAt(0)) + level.substring(1);
    }

    private static @Nullable Map<?, ?> levelEntry(Map<String, ?> player, String level) {
        for (Object e : player.get("levelTeams") instanceof List<?> l ? l : List.of()) {
            if (e instanceof Map<?, ?> m && level.equals(m.get("level"))) {
                return m;
            }
        }
        return null;
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static @Nullable Object or(@Nullable Object a) {
        return JsValues.truthy(a) ? a : null;
    }

    private static void putIfPresent(Map<String, Object> out, String key, Map<?, ?> from) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    private Document player(Object playerId) {
        Document player =
                compat.findOne(mongo.getDb(), "Player", compat.notDeleted("Player", Map.of("_id", playerId)), null);
        if (player == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Player not found", Map.of());
        }
        return player;
    }

    private Map<String, String> teamNames(List<@Nullable String> ids) {
        Set<String> unique = new LinkedHashSet<>();
        for (String id : ids) {
            if (id != null && !id.isEmpty()) {
                unique.add(id);
            }
        }
        Map<String, String> names = new HashMap<>();
        if (unique.isEmpty()) {
            return names;
        }
        for (Document t : compat.find(
                mongo.getDb(),
                "Team",
                compat.notDeleted("Team", Map.of("_id", Map.of("$in", new ArrayList<>(unique)))),
                "name")) {
            Object name = t.get("name");
            if (JsValues.truthy(name)) {
                names.put(JsValues.string(t.get("_id")), JsValues.string(name));
            }
        }
        return names;
    }

    private static Map<String, Object> teamCard(@Nullable String id, Map<String, String> names) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("_id", id);
        m.put("name", id != null && names.containsKey(id) ? names.get(id) : "Unknown team");
        return m;
    }

    /** {@code _card(player, names)}: who the player is and their team at every level. */
    private static Map<String, Object> card(Map<String, ?> player, Map<String, String> names) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("_id", player.get("_id"));
        out.put("name", nameOf(player));
        out.put("loginId", or(player.get("loginId")));
        out.put("email", or(player.get("email")));
        putIfPresent(out, "gender", player);
        putIfPresent(out, "dateOfBirth", player);
        out.put("oldTeam", JsValues.truthy(player.get("team")) ? teamCard(idOf(player.get("team")), names) : null);
        List<Map<String, Object>> levels = new ArrayList<>();
        for (CompetitionLevel l : CompetitionLevel.values()) {
            Map<?, ?> entry = levelEntry(player, l.wire());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("level", l.wire());
            row.put("label", levelLabel(l.wire()));
            row.put("team", entry != null ? teamCard(idOf(entry.get("team")), names) : null);
            row.put("setAt", entry == null ? null : or(entry.get("setAt")));
            row.put("setByType", entry == null ? null : or(entry.get("setByType")));
            row.put("via", entry == null ? null : or(entry.get("via")));
            levels.add(row);
        }
        out.put("levels", levels);
        return out;
    }

    private boolean locked(Map<String, ?> meet) {
        Instant at = CompetitionLock.lockInstant(meet.get("endDate"));
        return at != null && clock.instant().isAfter(at);
    }

    /** {@code _entries(player)}: every squad entry of this player, newest meet first. */
    private List<Map<String, Object>> entries(Map<String, ?> player) {
        String own = Objects.requireNonNull(idOf(player.get("_id")));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Document meet : compat.find(
                mongo.getDb(),
                "Competition",
                compat.notDeleted("Competition", Map.of("registeredTeams.players.player", player.get("_id"))),
                "name level place startDate endDate ageGroups customAgeGroups registeredTeams",
                new Document("startDate", -1),
                0,
                0)) {
            for (Object rt : list(meet.get("registeredTeams"))) {
                Map<?, ?> entry = null;
                for (Object e : list(JsValues.get(rt, "players"))) {
                    if (e instanceof Map<?, ?> m && own.equals(idOf(m.get("player")))) {
                        entry = m;
                        break;
                    }
                }
                if (entry == null) {
                    continue;
                }
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("dateOfBirth", player.get("dateOfBirth"));
                args.put("gender", entry.get("gender"));
                args.put("ageGroup", entry.get("ageGroup"));
                args.put("competition", meet);
                Map<String, Object> age = Eligibility.checkAgeGroup(
                        rulebooks.current(),
                        args,
                        clock.instant().atZone(ZoneOffset.UTC).getYear());
                Map<String, Object> competition = new LinkedHashMap<>();
                competition.put("_id", meet.get("_id"));
                for (String k : List.of("name", "level", "place", "startDate", "endDate")) {
                    putIfPresent(competition, k, meet);
                }
                competition.put("locked", locked(meet));
                Map<String, Object> team = new LinkedHashMap<>();
                team.put("_id", idOf(JsValues.get(rt, "team")));
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("competition", competition);
                row.put("team", team);
                putIfPresent(row, "ageGroup", entry);
                putIfPresent(row, "gender", entry);
                row.put("isSubmitted", JsValues.truthy(JsValues.get(rt, "isSubmitted")));
                row.put("paymentStatus", or(JsValues.get(rt, "paymentStatus")));
                String problem = JsValues.string(age.get("problem"));
                row.put(
                        "ageIssue",
                        Boolean.TRUE.equals(age.get("ok"))
                                ? null
                                : Character.toUpperCase(problem.charAt(0)) + problem.substring(1) + " ("
                                        + JsValues.string(age.get("age")) + " on 31 Dec "
                                        + JsValues.string(age.get("cutoffYear")) + ")");
                rows.add(row);
            }
        }
        return rows;
    }

    /** {@code detail(playerId)}: the player's teams per level, squad entries and open conflicts. */
    public Map<String, Object> detail(Object playerId) {
        Document player = player(playerId);
        List<Map<String, Object>> entries = entries(player);
        List<Document> conflicts = compat.find(
                mongo.getDb(),
                "PlayerTeamConflict",
                compat.notDeleted(
                        "PlayerTeamConflict",
                        Map.of("player", Objects.requireNonNull(player.get("_id")), "resolved", false)),
                null);
        List<@Nullable String> ids = new ArrayList<>();
        ids.add(idOf(player.get("team")));
        list(player.get("levelTeams")).forEach(e -> ids.add(idOf(JsValues.get(e, "team"))));
        entries.forEach(e -> ids.add(idOf(JsValues.get(e.get("team"), "_id"))));
        conflicts.forEach(c -> list(c.get("teams")).forEach(t -> ids.add(idOf(JsValues.get(t, "team")))));
        Map<String, String> names = teamNames(ids);
        Map<String, Object> out = card(player, names);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> e : entries) {
            Map<String, Object> row = new LinkedHashMap<>(e);
            String team = idOf(JsValues.get(e.get("team"), "_id"));
            String held = RosterRules.teamAtLevel(player, JsValues.get(e.get("competition"), "level"));
            row.put("team", teamCard(team, names));
            row.put("heldAtLevel", Objects.equals(held, team));
            rows.add(row);
        }
        out.put("entries", rows);
        List<Map<String, Object>> open = new ArrayList<>();
        for (Document c : conflicts) {
            List<Map<String, Object>> teams = new ArrayList<>();
            for (Object t : list(c.get("teams"))) {
                Map<String, Object> row = teamCard(idOf(JsValues.get(t, "team")), names);
                row.put("competitions", list(JsValues.get(t, "competitions")).size());
                teams.add(row);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", c.get("_id"));
            row.put("level", c.get("level"));
            row.put("teams", teams);
            open.add(row);
        }
        out.put("conflicts", open);
        return out;
    }

    /**
     * {@code removeEntries(actor, playerId, { level })}: out of the current team's squads at the level in every meet
     * still open (locked meets are history). Payments are not touched; each squad says whether it was paid for.
     */
    public Map<String, Object> removeEntries(Object actorId, Object playerId, @Nullable Object given) {
        // the validator compares the stringified value; the service wants the level itself
        if (!(given instanceof String level
                && java.util.Arrays.stream(CompetitionLevel.values())
                        .anyMatch(l -> l.wire().equals(level)))) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Choose a competition level", Map.of());
        }
        Document player = player(playerId);
        String current = RosterRules.teamAtLevel(player, level);
        if (current == null) {
            throw ApiException.of(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    nameOf(player) + " has no team for " + levelLabel(level) + ".",
                    Map.of());
        }
        List<Map<String, Object>> removed = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> e : entries(player)) {
            Object meet = e.get("competition");
            if (!level.equals(JsValues.get(meet, "level"))
                    || !current.equals(JsValues.get(e.get("team"), "_id"))
                    || Boolean.TRUE.equals(JsValues.get(meet, "locked"))) {
                continue;
            }
            Object meetId = Objects.requireNonNull(JsValues.get(meet, "_id"));
            pull(meetId, current, player.get("_id"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", meetId);
            row.put("name", JsValues.get(meet, "name"));
            row.put("paid", Boolean.TRUE.equals(e.get("isSubmitted")) || "completed".equals(e.get("paymentStatus")));
            removed.add(row);
            ids.add(JsValues.string(meetId));
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("level", level);
        details.put("team", current);
        details.put("competitions", ids);
        try {
            audit.logAction(new AuditLogs.Entry(
                    actorId,
                    "superadmin",
                    "PLAYER_TEAM_ENTRIES_REMOVED",
                    "player",
                    JsValues.string(playerId),
                    details));
        } catch (RuntimeException ex) {
            log.error("Could not write the player-team audit log (action=PLAYER_TEAM_ENTRIES_REMOVED)", ex);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("removed", removed);
        out.put("player", detail(Objects.requireNonNull(player.get("_id"))));
        return out;
    }

    /** competition.repository.js {@code removePlayerFromRegistration}: pulled from the team's squad, by team. */
    private void pull(Object competitionId, String teamId, @Nullable Object playerId) {
        ObjectId team = new ObjectId(teamId);
        mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        new Document("_id", competitionId)
                                .append("isDeleted", new Document("$ne", true))
                                .append("registeredTeams.team", team),
                        new Document(
                                        "$pull",
                                        new Document(
                                                "registeredTeams.$[registration].players",
                                                new Document("player", playerId)))
                                .append("$set", new Document("updatedAt", new Date(clock.millis()))),
                        new UpdateOptions().arrayFilters(List.of(new Document("registration.team", team))));
    }
}
