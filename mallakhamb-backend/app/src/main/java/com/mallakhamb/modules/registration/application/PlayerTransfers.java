package com.mallakhamb.modules.registration.application;

import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.team.TeamChampionship;
import com.mallakhamb.modules.qualification.application.QualificationRecompute;
import com.mallakhamb.modules.registration.api.RosterRules;
import com.mallakhamb.platform.access.CompetitionLock;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.model.UpdateOptions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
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
 * team-admin.service.js {@code previewTransfer} and {@code transfer} (Super Admin "move a player"): the player's
 * entries at a level move from their team to another, score rows with them, then the team at the level is corrected.
 * Not atomic, as in Node: each step is its own write.
 */
@Service
public class PlayerTransfers {

    private static final Logger log = LoggerFactory.getLogger(PlayerTransfers.class);

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final PlayerTeamsAdmin playerTeams;
    private final QualificationRecompute qualification;
    private final Corrections corrections;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public PlayerTransfers(
            MongoTemplate mongo,
            MongooseCompat compat,
            PlayerTeamsAdmin playerTeams,
            QualificationRecompute qualification,
            Corrections corrections,
            RulebookRegistry rulebooks,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.playerTeams = playerTeams;
        this.qualification = qualification;
        this.corrections = corrections;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    private static ApiException error(ErrorCode code, String message, Map<String, ?> details) {
        return ApiException.of(code, message, details);
    }

    private static @Nullable String idOf(@Nullable Object value) {
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return id == null ? null : JsValues.string(id);
    }

    private static boolean same(@Nullable Object a, @Nullable Object b) {
        return a != null && b != null && Objects.equals(idOf(a), idOf(b));
    }

    private static boolean validId(@Nullable Object v) {
        return v instanceof ObjectId || (v instanceof String s && s.length() == 24 && ObjectId.isValid(s));
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    /** player-team.util.js {@code levelLabel}: 'DSO', else the level capitalised. */
    private static String levelLabel(String level) {
        return "dso".equals(level)
                ? "DSO"
                : level.isEmpty() ? "" : Character.toUpperCase(level.charAt(0)) + level.substring(1);
    }

    private @Nullable Document byId(String collection, Object id) {
        return mongo.getDb()
                .getCollection(collection)
                .find(new Document("_id", id))
                .first();
    }

    private record Parties(Document player, @Nullable Document from, Document to, String level) {}

    /** {@code _transferParties(playerId, toTeamId, level)}: who moves, from which team (if any), to which. */
    private Parties parties(@Nullable Object playerId, @Nullable Object toTeamId, @Nullable Object level) {
        if (!validId(playerId)) {
            throw error(ErrorCode.VALIDATION_ERROR, "Invalid player id", Map.of());
        }
        Document player = byId("players", new ObjectId(JsValues.string(playerId)));
        if (player == null) {
            throw error(ErrorCode.NOT_FOUND, "Player not found", Map.of());
        }
        if (!validId(toTeamId)) {
            throw error(ErrorCode.VALIDATION_ERROR, "Invalid team id", Map.of());
        }
        Document to = byId("teams", new ObjectId(JsValues.string(toTeamId)));
        if (to == null || Boolean.FALSE.equals(to.get("isActive"))) {
            throw error(ErrorCode.NOT_FOUND, "Team not found", Map.of());
        }
        if (!JsValues.truthy(level)) {
            throw error(ErrorCode.VALIDATION_ERROR, "Choose a competition level", Map.of());
        }
        String lvl = JsValues.string(level);
        String currentId = RosterRules.teamAtLevel(player, level);
        if (currentId == null && list(player.get("levelTeams")).isEmpty()) {
            currentId = idOf(player.get("team"));
        }
        Document from = currentId == null ? null : byId("teams", new ObjectId(currentId));
        if (from != null && same(from.get("_id"), to.get("_id"))) {
            throw error(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    Corrections.personName(player) + " is already with " + JsValues.string(to.get("name")) + " for "
                            + levelLabel(lvl),
                    Map.of());
        }
        return new Parties(player, from, to, lvl);
    }

    /** {@code _entryOf(meet, playerId)}: the registration that holds the player, and the entry. */
    private static Map<?, ?> @Nullable [] entryOf(Map<?, ?> meet, Object playerId) {
        for (Object reg : list(meet.get("registeredTeams"))) {
            for (Object p : list(JsValues.get(reg, "players"))) {
                if (same(JsValues.get(p, "player"), playerId)) {
                    return new Map<?, ?>[] {(Map<?, ?>) reg, (Map<?, ?>) p};
                }
            }
        }
        return null;
    }

    private boolean locked(Map<?, ?> meet) {
        Instant at = CompetitionLock.lockInstant(meet.get("endDate"));
        return at != null && clock.instant().isAfter(at);
    }

    /** {@code previewTransfer({ playerId, toTeamId, level })}: what a transfer would touch. */
    public Map<String, Object> preview(@Nullable Object playerId, @Nullable Object toTeamId, @Nullable Object level) {
        return preview(parties(playerId, toTeamId, level));
    }

    private Map<String, Object> preview(Parties p) {
        Document projection = new Document("name", 1)
                .append("level", 1)
                .append("endDate", 1)
                .append("startDate", 1)
                .append("maxTeamSize", 1)
                .append("registeredTeams", 1);
        List<Document> meets = mongo.getDb()
                .getCollection("competitions")
                .find(new Document("level", p.level())
                        .append("registeredTeams.players.player", p.player().get("_id"))
                        .append("isDeleted", new Document("$ne", true)))
                .projection(projection)
                .sort(new Document("startDate", -1))
                .into(new ArrayList<>());
        List<Map<String, Object>> competitions = new ArrayList<>();
        for (Document m : meets) {
            Map<?, ?>[] found = entryOf(m, Objects.requireNonNull(p.player().get("_id")));
            Map<?, ?> target = null;
            for (Object rt : list(m.get("registeredTeams"))) {
                if (same(JsValues.get(rt, "team"), p.to().get("_id"))) {
                    target = (Map<?, ?>) rt;
                    break;
                }
            }
            if (found == null
                    || p.from() == null
                    || !same(JsValues.get(found[0], "team"), p.from().get("_id"))) {
                continue;
            }
            Map<String, Object> entered = new LinkedHashMap<>();
            entered.put("team", idOf(found[0].get("team")));
            entered.put("ageGroup", found[1].get("ageGroup"));
            entered.put("gender", found[1].get("gender"));
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("_id", m.get("_id"));
            c.put("name", m.get("name"));
            c.put("finished", locked(m));
            c.put("enteredFor", entered);
            c.put("targetEntered", target != null);
            c.put(
                    "targetHasRoom",
                    TeamChampionship.hasRoomInSquad(
                            rulebooks.current(),
                            m.get("maxTeamSize"),
                            target == null ? List.of() : list(target.get("players")),
                            found[1].get("gender"),
                            found[1].get("ageGroup"),
                            null));
            competitions.add(c);
        }
        Map<String, Object> player = new LinkedHashMap<>();
        player.put("_id", p.player().get("_id"));
        player.put("name", Corrections.personName(p.player()));
        player.put(
                "loginId",
                JsValues.truthy(p.player().get("loginId")) ? p.player().get("loginId") : null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("player", player);
        out.put("level", p.level());
        out.put("levelLabel", levelLabel(p.level()));
        out.put("from", p.from() == null ? null : card(p.from()));
        out.put("to", card(p.to()));
        out.put("competitions", competitions);
        return out;
    }

    private static Map<String, Object> card(Document team) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("_id", team.get("_id"));
        m.put("name", team.get("name"));
        return m;
    }

    /**
     * {@code transfer(actor, { playerId, toTeamId, level, competitionIds, overrideLimit, reason })}: the chosen entries
     * (all at the level by default) move, a full target squad refused unless overridden; then the level is corrected.
     */
    public Map<String, Object> transfer(Corrections.Actor actor, Map<String, Object> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Parties p = parties(body.get("playerId"), body.get("toTeamId"), body.get("level"));
        Map<String, Object> preview = preview(p);
        Set<String> chosen = null;
        if (body.get("competitionIds") instanceof List<?> ids) {
            chosen = new LinkedHashSet<>();
            for (Object id : ids) {
                chosen.add(JsValues.string(id));
            }
        }
        List<Map<?, ?>> plan = new ArrayList<>();
        for (Object o : list(preview.get("competitions"))) {
            Map<?, ?> c = (Map<?, ?>) o;
            if (chosen == null || chosen.contains(JsValues.string(c.get("_id")))) {
                plan.add(c);
            }
        }
        List<Map<?, ?>> full = plan.stream()
                .filter(c -> !Boolean.TRUE.equals(c.get("targetHasRoom")))
                .toList();
        if (!full.isEmpty() && !JsValues.truthy(body.get("overrideLimit"))) {
            List<Object> named = new ArrayList<>();
            List<String> names = new ArrayList<>();
            for (Map<?, ?> c : full) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("_id", c.get("_id"));
                m.put("name", c.get("name"));
                named.add(m);
                names.add(JsValues.string(c.get("name")));
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("reason", "SQUAD_FULL");
            details.put("competitions", named);
            throw error(
                    ErrorCode.BUSINESS_RULE_VIOLATION,
                    JsValues.string(p.to().get("name")) + "'s squad is full in " + String.join(", ", names)
                            + ". Tick \"allow a full squad\" to move anyway.",
                    details);
        }
        Object playerId = Objects.requireNonNull(p.player().get("_id"));
        List<Map<String, Object>> moved = new ArrayList<>();
        for (Map<?, ?> c : plan) {
            Document meet = byId("competitions", Objects.requireNonNull(c.get("_id")));
            Map<?, ?>[] found = meet == null ? null : entryOf(meet, playerId);
            if (meet == null
                    || found == null
                    || p.from() == null
                    || !same(found[0].get("team"), p.from().get("_id"))) {
                continue;
            }
            boolean created = false;
            boolean targetEntered = list(meet.get("registeredTeams")).stream()
                    .anyMatch(rt -> same(JsValues.get(rt, "team"), p.to().get("_id")));
            if (!targetEntered) {
                boolean submitted = JsValues.truthy(found[0].get("isSubmitted"));
                Map<String, Object> reg = new LinkedHashMap<>();
                reg.put("team", p.to().get("_id"));
                reg.put("coach", p.to().get("coach"));
                reg.put("players", List.of());
                reg.put("isSubmitted", submitted);
                reg.put("paymentStatus", submitted ? "completed" : "pending");
                reg.put("isActive", true);
                // sent as cast: the compat update would re-cast the entry into the schema's order
                mongo.getDb()
                        .getCollection("competitions")
                        .updateOne(
                                new Document("_id", meet.get("_id"))
                                        .append("registeredTeams.team", new Document("$ne", p.to().get("_id"))),
                                new Document("$push", new Document("registeredTeams", pushedRegistration(reg)))
                                        .append("$set", new Document("updatedAt", new Date(clock.millis()))));
                created = true;
            }
            String fromId = Objects.requireNonNull(idOf(p.from().get("_id")));
            String toId = Objects.requireNonNull(idOf(p.to().get("_id")));
            playerTeams.pull(Objects.requireNonNull(meet.get("_id")), fromId, playerId);
            Map<String, Object> carried = new LinkedHashMap<>();
            found[1].forEach((k, v) -> {
                if (!"_id".equals(k)) {
                    carried.put(String.valueOf(k), v);
                }
            });
            carried.put("player", playerId);
            addToRegistration(Objects.requireNonNull(meet.get("_id")), toId, carried);
            int scores = rehomeScores(meet.get("_id"), p.from().get("_id"), p.to().get("_id"), playerId);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("competition", JsValues.string(meet.get("_id")));
            m.put("name", meet.get("name"));
            m.put("createdRegistration", created);
            m.put("scoresMoved", scores);
            moved.add(m);
            if (scores > 0) {
                try {
                    qualification.recomputeAll(Objects.requireNonNull(meet.get("_id")));
                } catch (RuntimeException e) {
                    log.atWarn().addKeyValue("error", e.getMessage()).log("Finals not recomputed after a transfer");
                }
            }
        }
        String reason = "Transfer: " + why;
        if (p.from() != null) {
            try {
                playerTeams.correct(actor.id(), playerId, p.level(), p.to().get("_id"), reason);
            } catch (ApiException e) {
                // entries left behind on purpose (unticked meets) still block it
                if (!"ENTERED_FOR_OLD_TEAM".equals(e.details().get("reason"))) {
                    throw e;
                }
            }
        } else {
            playerTeams.correct(actor.id(), playerId, p.level(), p.to().get("_id"), reason);
        }
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("team", p.from() == null ? null : p.from().get("name"));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("team", p.to().get("name"));
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("level", p.level());
        extra.put("from", p.from() == null ? null : idOf(p.from().get("_id")));
        extra.put("to", JsValues.string(p.to().get("_id")));
        extra.put("moved", moved);
        String name = Corrections.personName(p.player());
        corrections.record(
                actor, "player", playerId, "PLAYER_TRANSFERRED", name, why, before, after, null, false, null, extra);
        Map<String, Object> player = new LinkedHashMap<>();
        player.put("_id", playerId);
        player.put("name", name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("player", player);
        out.put("from", p.from() == null ? null : p.from().get("name"));
        out.put("to", p.to().get("name"));
        out.put("moved", moved);
        return out;
    }

    /**
     * A registration as Mongoose casts an update's {@code $push}: the given keys, its new {@code _id}, then the defaults
     * it lacks ({@code paidEntries: []}).
     */
    private Document pushedRegistration(Map<String, Object> reg) {
        Document cast = compat.castPushedEntry("Competition", "registeredTeams", reg);
        compat.castPushedEntry("Competition", "registeredTeams", reg, true).forEach(cast::putIfAbsent);
        return cast;
    }

    /** competition.repository.js {@code addPlayerToRegistration}: pushed into the team's squad, by team. */
    private void addToRegistration(Object competitionId, String teamId, Map<String, Object> entry) {
        ObjectId team = new ObjectId(teamId);
        mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        new Document("_id", competitionId)
                                .append("isDeleted", new Document("$ne", true))
                                .append("registeredTeams.team", team),
                        new Document(
                                        "$push",
                                        new Document(
                                                "registeredTeams.$[registration].players",
                                                compat.castPushedEntry(
                                                        "Competition", "registeredTeams.players", entry)))
                                .append("$set", new Document("updatedAt", new Date(clock.millis()))),
                        new UpdateOptions().arrayFilters(List.of(new Document("registration.team", team))));
    }

    /**
     * {@code _rehomeScores}: the athlete's rows from the old team's sheets to the new team's (a sheet created when it
     * has none), raw collection writes as in Node (no timestamps on the updates).
     */
    private int rehomeScores(
            @Nullable Object competitionId, @Nullable Object fromTeam, @Nullable Object toTeam, Object playerId) {
        var scores = mongo.getDb().getCollection("scores");
        List<Document> sheets = scores.find(new Document("competition", competitionId)
                        .append("teamId", fromTeam)
                        .append("playerScores.playerId", playerId))
                .into(new ArrayList<>());
        int count = 0;
        for (Document sheet : sheets) {
            List<Object> rows = new ArrayList<>();
            for (Object r : list(sheet.get("playerScores"))) {
                if (same(JsValues.get(r, "playerId"), playerId)) {
                    rows.add(r);
                }
            }
            if (rows.isEmpty()) {
                continue;
            }
            Document key = new Document("competition", sheet.get("competition"))
                    .append("teamId", toTeam)
                    .append("gender", sheet.get("gender"))
                    .append("ageGroup", sheet.get("ageGroup"))
                    .append("competitionType", sheet.get("competitionType"));
            Document exists =
                    scores.find(key).projection(new Document("_id", 1)).first();
            if (exists != null) {
                scores.updateOne(
                        new Document("_id", exists.get("_id")),
                        new Document("$push", new Document("playerScores", new Document("$each", rows))));
            } else {
                Document fresh = new Document();
                sheet.forEach((k, v) -> {
                    if (!List.of("_id", "__v", "playerScores", "createdAt", "updatedAt")
                            .contains(k)) {
                        fresh.put(k, v);
                    }
                });
                fresh.putAll(key);
                fresh.put("playerScores", rows);
                Date now = new Date(clock.millis());
                fresh.put("createdAt", now);
                fresh.put("updatedAt", now);
                scores.insertOne(fresh);
            }
            scores.updateOne(
                    new Document("_id", sheet.get("_id")),
                    new Document("$pull", new Document("playerScores", new Document("playerId", playerId))));
            count += rows.size();
        }
        return count;
    }
}
