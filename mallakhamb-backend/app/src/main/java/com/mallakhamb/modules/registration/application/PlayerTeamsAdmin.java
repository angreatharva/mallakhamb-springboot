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

    private static final List<String> HISTORY_ACTIONS = List.of(
            "PLAYER_TEAM_SET",
            "PLAYER_TEAM_CORRECTED",
            "PLAYER_TEAM_ENTRIES_REMOVED",
            "PLAYER_TEAM_CONFLICT_RESOLVED",
            "WALK_IN_PLAYER_LINKED",
            "WALK_IN_DIFFERENT_CHILD");

    /** {@code literal(v)}: the text as a regex that matches it exactly. */
    private static String literal(String v) {
        return v.replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
    }

    /** {@code search(q)}: up to 20 players whose name, Player ID or email holds the text (two characters at least). */
    public List<Map<String, Object>> search(@Nullable Object query) {
        String q = (JsValues.truthy(query) ? JsValues.string(query) : "").strip();
        if (q.length() < 2) {
            return List.of();
        }
        org.bson.BsonRegularExpression like = new org.bson.BsonRegularExpression(literal(q), "i");
        List<Object> or = new ArrayList<>();
        for (String k : List.of("firstName", "lastName", "loginId", "email")) {
            or.add(new Document(k, like));
        }
        String[] words = q.split("\\s+");
        if (words.length > 1) {
            String rest = String.join(" ", java.util.Arrays.asList(words).subList(1, words.length));
            or.add(new Document("firstName", new org.bson.BsonRegularExpression("^" + literal(words[0]), "i"))
                    .append("lastName", new org.bson.BsonRegularExpression("^" + literal(rest), "i")));
        }
        List<Document> found = compat.find(
                mongo.getDb(),
                "Player",
                compat.notDeleted("Player", new Document("$or", or)),
                null,
                new Document("firstName", 1).append("lastName", 1),
                0,
                20);
        List<@Nullable String> ids = new ArrayList<>();
        for (Document p : found) {
            ids.add(idOf(p.get("team")));
            list(p.get("levelTeams")).forEach(e -> ids.add(idOf(JsValues.get(e, "team"))));
        }
        Map<String, String> names = teamNames(ids);
        return found.stream().map(p -> card(p, names)).toList();
    }

    /** {@code listConflicts()}: the open conflicts, oldest first (500 at most). */
    public List<Map<String, Object>> listConflicts() {
        List<Document> open = compat.find(
                mongo.getDb(),
                "PlayerTeamConflict",
                compat.notDeleted("PlayerTeamConflict", Map.of("resolved", false)),
                null,
                new Document("createdAt", 1),
                0,
                500);
        Map<String, Document> byId = new HashMap<>();
        if (!open.isEmpty()) {
            List<Object> playerIds = open.stream().map(c -> c.get("player")).toList();
            for (Document p : compat.find(
                    mongo.getDb(),
                    "Player",
                    compat.notDeleted("Player", Map.of("_id", Map.of("$in", playerIds))),
                    "firstName lastName loginId dateOfBirth")) {
                byId.put(JsValues.string(p.get("_id")), p);
            }
        }
        List<@Nullable String> ids = new ArrayList<>();
        open.forEach(c -> list(c.get("teams")).forEach(t -> ids.add(idOf(JsValues.get(t, "team")))));
        Map<String, String> names = teamNames(ids);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document c : open) {
            Document p = byId.get(idOf(c.get("player")));
            Map<String, Object> player = new LinkedHashMap<>();
            if (p != null) {
                player.put("_id", p.get("_id"));
                player.put("name", nameOf(p));
                putIfPresent(player, "loginId", p);
            } else {
                player.put("_id", idOf(c.get("player")));
                player.put("name", "Deleted player");
                player.put("loginId", null);
            }
            List<Map<String, Object>> teams = new ArrayList<>();
            for (Object t : list(c.get("teams"))) {
                Map<String, Object> row = teamCard(idOf(JsValues.get(t, "team")), names);
                row.put("competitions", list(JsValues.get(t, "competitions")).size());
                teams.add(row);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", c.get("_id"));
            putIfPresent(row, "level", c);
            row.put("label", levelLabel(JsValues.string(c.get("level"))));
            row.put("player", player);
            row.put("teams", teams);
            out.add(row);
        }
        return out;
    }

    /** {@code history({ level, teamId, playerId, page })}: the player-team audit trail, newest first, 50 a page. */
    public Map<String, Object> history(
            @Nullable Object level, @Nullable Object teamId, @Nullable Object playerId, @Nullable Object page) {
        Document query = new Document("action", new Document("$in", HISTORY_ACTIONS));
        if (JsValues.truthy(playerId)) {
            query.put("resourceId", JsValues.string(playerId));
        }
        if (JsValues.truthy(level)) {
            query.put("details.level", level);
        }
        if (JsValues.truthy(teamId)) {
            List<Object> or = new ArrayList<>();
            for (String k : List.of("details.team", "details.from", "details.to", "details.namesakeTeam")) {
                or.add(new Document(k, JsValues.string(teamId)));
            }
            query.put("$or", or);
        }
        double n = com.mallakhamb.engines.js.Js.toNumber(page == null ? com.mallakhamb.engines.js.Js.UNDEFINED : page);
        int pageNo = (int) Math.max(Double.isNaN(n) || n == 0 ? 1 : n, 1);
        int size = 50;
        var auditlogs = mongo.getDb().getCollection("auditlogs");
        List<Document> rows = auditlogs
                .find(query)
                .sort(new Document("createdAt", -1))
                .skip((pageNo - 1) * size)
                .limit(size)
                .into(new ArrayList<>());
        long total = auditlogs.countDocuments(query);
        List<Object> playerIds = new ArrayList<>(new LinkedHashSet<>(rows.stream()
                .map(r -> r.get("resourceId"))
                .filter(JsValues::truthy)
                .map(o -> (Object) o)
                .toList()));
        Map<String, Document> byId = new HashMap<>();
        if (!playerIds.isEmpty()) {
            for (Document p : compat.find(
                    mongo.getDb(),
                    "Player",
                    compat.notDeleted("Player", Map.of("_id", Map.of("$in", playerIds))),
                    "firstName lastName loginId")) {
                byId.put(JsValues.string(p.get("_id")), p);
            }
        }
        List<@Nullable String> ids = new ArrayList<>();
        for (Document r : rows) {
            for (String k : List.of("team", "from", "to")) {
                Object v = JsValues.get(r.get("details"), k);
                ids.add(v == null ? null : JsValues.string(v));
            }
        }
        Map<String, String> names = teamNames(ids);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document r : rows) {
            Object details = r.get("details");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", r.get("_id"));
            putIfPresent(row, "at", Map.of("at", r.get("createdAt") == null ? "" : r.get("createdAt")));
            if (!r.containsKey("createdAt")) {
                row.remove("at");
            }
            row.put("action", r.get("action"));
            Map<String, Object> by = new LinkedHashMap<>();
            putIfPresent(by, "type", Map.of("type", r.get("adminType") == null ? "" : r.get("adminType")));
            if (!r.containsKey("adminType")) {
                by.remove("type");
            }
            by.put("id", idOf(r.get("adminId")));
            row.put("by", by);
            Object resourceId = r.get("resourceId");
            Document p = resourceId == null ? null : byId.get(JsValues.string(resourceId));
            Map<String, Object> player = new LinkedHashMap<>();
            player.put("_id", resourceId);
            if (p != null) {
                player.put("name", nameOf(p));
                putIfPresent(player, "loginId", p);
            } else {
                player.put("name", null);
            }
            row.put("player", player);
            row.put("level", or(JsValues.get(details, "level")));
            for (String k : List.of("team", "from", "to")) {
                Object v = JsValues.get(details, k);
                row.put(k, JsValues.truthy(v) ? names.get(JsValues.string(v)) : null);
            }
            for (String k : List.of("via", "reason", "namesake")) {
                row.put(k, or(JsValues.get(details, k)));
            }
            out.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", pageNo);
        result.put("rows", out);
        return result;
    }

    private static ApiException rule(String message, Map<String, ?> details) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, details);
    }

    private static boolean isLevel(@Nullable Object level) {
        return level instanceof String l
                && java.util.Arrays.stream(CompetitionLevel.values())
                        .anyMatch(v -> v.wire().equals(l));
    }

    private void logged(Object actorId, String action, Object playerId, Map<String, Object> details) {
        try {
            audit.logAction(
                    new AuditLogs.Entry(actorId, "superadmin", action, "player", JsValues.string(playerId), details));
        } catch (RuntimeException ex) {
            log.error("Could not write the player-team audit log (action={})", action, ex);
        }
    }

    /** The stored level entry, in the schema's order: {@code { level, team, setAt, setBy, setByType, via }}. */
    private Document levelEntryDoc(@Nullable Object level, @Nullable Object teamId, Object actorId, String via) {
        return new Document("level", level)
                .append("team", oid(teamId))
                .append("setAt", new Date(clock.millis()))
                .append("setBy", oid(actorId))
                .append("setByType", "superadmin")
                .append("via", via);
    }

    private static @Nullable Object oid(@Nullable Object id) {
        return id instanceof String s && ObjectId.isValid(s) ? new ObjectId(s) : id;
    }

    /** player.repository.js {@code setTeamAtLevel(playerId, entry)}: pushed while the level is free; the old team filled when empty. */
    private boolean setTeamAtLevel(Object playerId, Document entry) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", playerId);
        filter.put("levelTeams.level", Map.of("$ne", entry.get("level")));
        boolean pushed =
                compat.updateOne(mongo.getDb(), "Player", filter, Map.of("$push", Map.of("levelTeams", entry)), false)
                                .getModifiedCount()
                        > 0;
        if (pushed) {
            Map<String, Object> noTeam = new LinkedHashMap<>();
            noTeam.put("_id", playerId);
            noTeam.put("team", null);
            compat.updateOne(mongo.getDb(), "Player", noTeam, Map.of("$set", Map.of("team", entry.get("team"))), false);
        }
        return pushed;
    }

    /** player.repository.js {@code replaceTeamAtLevel(playerId, level, fromTeam, entry)}: guarded on the team being replaced. */
    private boolean replaceTeamAtLevel(Object playerId, Object level, @Nullable Object fromTeam, Document entry) {
        Map<String, Object> filter = new LinkedHashMap<>();
        filter.put("_id", playerId);
        filter.put("levelTeams", Map.of("$elemMatch", new Document("level", level).append("team", fromTeam)));
        return compat.updateOne(mongo.getDb(), "Player", filter, Map.of("$set", Map.of("levelTeams.$", entry)), false)
                        .getModifiedCount()
                > 0;
    }

    /**
     * {@code correct(actor, playerId, { level, teamId, reason })}: the team at one level set or replaced; refused while
     * the player is still entered for the old team in an open meet at that level. The level's open conflicts close.
     */
    public Map<String, Object> correct(
            Object actorId, Object playerId, @Nullable Object level, @Nullable Object teamId, @Nullable Object reason) {
        if (!isLevel(level)) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Choose a competition level", Map.of());
        }
        String why = JsValues.truthy(reason) ? JsValues.string(reason).strip() : "";
        if (why.length() < 5) {
            throw ApiException.of(ErrorCode.VALIDATION_ERROR, "Give a reason (at least 5 characters)", Map.of());
        }
        String lvl = (String) Objects.requireNonNull(level);
        Document team = teamId == null
                ? null
                : compat.findOne(mongo.getDb(), "Team", compat.notDeleted("Team", Map.of("_id", teamId)), null);
        if (team == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Team not found", Map.of());
        }
        Document player = player(playerId);
        String current = RosterRules.teamAtLevel(player, lvl);
        String target = Objects.requireNonNull(idOf(team.get("_id")));
        if (target.equals(current)) {
            throw rule(
                    nameOf(player) + " is already with " + JsValues.string(team.get("name")) + " for " + levelLabel(lvl)
                            + ".",
                    Map.of());
        }
        if (current != null) {
            List<Map<String, Object>> blocking = new ArrayList<>();
            for (Map<String, Object> e : entries(player)) {
                Object meet = e.get("competition");
                if (lvl.equals(JsValues.get(meet, "level"))
                        && current.equals(JsValues.get(e.get("team"), "_id"))
                        && !Boolean.TRUE.equals(JsValues.get(meet, "locked"))) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("_id", JsValues.get(meet, "_id"));
                    m.put("name", JsValues.get(meet, "name"));
                    blocking.add(m);
                }
            }
            if (!blocking.isEmpty()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("reason", "ENTERED_FOR_OLD_TEAM");
                details.put("competitions", blocking);
                throw rule(
                        nameOf(player) + " is still entered for their current " + levelLabel(lvl) + " team in "
                                + blocking.size()
                                + " open competition(s). Remove them from those squads first.",
                        details);
            }
        }
        Object playerKey = Objects.requireNonNull(player.get("_id"));
        Document entry = levelEntryDoc(lvl, team.get("_id"), actorId, "superadmin-correction");
        boolean changed = current != null
                ? replaceTeamAtLevel(
                        playerKey,
                        lvl,
                        Objects.requireNonNull(levelEntry(player, lvl)).get("team"),
                        entry)
                : setTeamAtLevel(playerKey, entry);
        if (!changed) {
            throw rule("This player's team at that level changed meanwhile. Reload and try again.", Map.of());
        }
        Document fresh = player(playerKey);
        if (current != null
                && current.equals(idOf(fresh.get("team")))
                && list(fresh.get("levelTeams")).stream()
                        .noneMatch(e -> current.equals(idOf(JsValues.get(e, "team"))))) {
            compat.findOneAndUpdate(
                    mongo.getDb(), "Player", Map.of("_id", playerKey), Map.of("$set", Map.of("team", team.get("_id"))));
        }
        Map<String, Object> resolve = new LinkedHashMap<>();
        resolve.put("resolved", true);
        resolve.put("resolvedAt", new Date(clock.millis()));
        resolve.put("resolvedBy", actorId);
        resolve.put("resolvedTeam", team.get("_id"));
        Map<String, Object> open = new LinkedHashMap<>();
        open.put("player", playerKey);
        open.put("level", lvl);
        open.put("resolved", false);
        compat.updateMany(mongo.getDb(), "PlayerTeamConflict", open, Map.of("$set", resolve));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("level", lvl);
        details.put("from", current);
        details.put("to", target);
        details.put("team", target);
        details.put("reason", why);
        logged(actorId, "PLAYER_TEAM_CORRECTED", playerKey, details);
        return detail(playerKey);
    }

    /** {@code resolveConflict(actor, conflictId, { teamId })}: the level set to one of the teams that entered the player. */
    public Map<String, Object> resolveConflict(Object actorId, Object conflictId, @Nullable Object teamId) {
        Document conflict = compat.findOne(
                mongo.getDb(),
                "PlayerTeamConflict",
                compat.notDeleted("PlayerTeamConflict", Map.of("_id", conflictId)),
                null);
        if (conflict == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Conflict not found", Map.of());
        }
        if (Boolean.TRUE.equals(conflict.get("resolved"))) {
            throw rule("This conflict is already resolved.", Map.of());
        }
        String team = idOf(teamId);
        if (list(conflict.get("teams")).stream().noneMatch(t -> Objects.equals(idOf(JsValues.get(t, "team")), team))) {
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR,
                    "Choose one of the teams that entered the player at this level",
                    Map.of());
        }
        Object level = conflict.get("level");
        Document player = player(Objects.requireNonNull(conflict.get("player")));
        String current = RosterRules.teamAtLevel(player, level);
        if (current != null && !current.equals(team)) {
            throw rule(
                    nameOf(player) + " already has a team for " + levelLabel(JsValues.string(level))
                            + " \u2014 use Correct instead.",
                    Map.of());
        }
        Object playerKey = Objects.requireNonNull(player.get("_id"));
        if (current == null
                && !setTeamAtLevel(
                        playerKey,
                        levelEntryDoc(level, Objects.requireNonNull(teamId), actorId, "conflict-resolved"))) {
            throw rule("This player's team at that level changed meanwhile. Reload and try again.", Map.of());
        }
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("resolved", true);
        set.put("resolvedAt", new Date(clock.millis()));
        set.put("resolvedBy", actorId);
        set.put("resolvedTeam", teamId);
        compat.findOneAndUpdate(
                mongo.getDb(), "PlayerTeamConflict", Map.of("_id", conflict.get("_id")), Map.of("$set", set));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("level", level);
        details.put("team", team);
        logged(actorId, "PLAYER_TEAM_CONFLICT_RESOLVED", playerKey, details);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resolved", true);
        return out;
    }

    /** competition.repository.js {@code removePlayerFromRegistration}: pulled from the team's squad, by team. */
    void pull(Object competitionId, String teamId, @Nullable Object playerId) {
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
