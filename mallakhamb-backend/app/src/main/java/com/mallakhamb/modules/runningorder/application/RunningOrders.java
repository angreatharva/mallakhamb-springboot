package com.mallakhamb.modules.runningorder.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.js.JsSort;
import com.mallakhamb.engines.js.JsValidationError;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.modules.team.application.SubmittedTeams;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.random.RandomInts;
import com.mallakhamb.platform.text.LocaleCompare;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * performance-order.service.js: a category's running order, the admin's lot draw and the panel's drag-to-reorder.
 * The {@code performance_order_updated} broadcast waits for Stage 5.
 */
@Service
public class RunningOrders {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(RunningOrders.class);

    /** judge-assignment.util.js {@code SEQUENCE_JUDGE_TYPES}. */
    private static final List<String> SEQUENCE_JUDGE_TYPES = List.of("Senior Judge", "Scorer");

    private static final String MODEL = "PerformanceOrder";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final SubmittedTeams submitted;
    private final Clock clock;

    private final com.mallakhamb.realtime.api.RealtimePublisher publisher;

    public RunningOrders(
            MongoTemplate mongo,
            MongooseCompat compat,
            SubmittedTeams submitted,
            Clock clock,
            com.mallakhamb.realtime.api.RealtimePublisher publisher) {
        this.mongo = mongo;
        this.compat = compat;
        this.submitted = submitted;
        this.clock = clock;
        this.publisher = publisher;
    }

    /**
     * {@code broadcast(identity, reason, roster, actor, extra)}: {@code performance_order_updated} to both forms of the
     * category's scoring room, once per socket, so every tablet on the panel sees the new order.
     */
    private void broadcast(
            Map<String, Object> identity,
            String reason,
            Map<String, Object> roster,
            Actor actor,
            @Nullable String teamId) {
        try {
            Map<String, Object> p = new LinkedHashMap<>();
            if (teamId != null) {
                p.put("teamId", teamId);
            }
            p.put("reason", reason);
            p.put("competition", idStr(identity.get("competition")));
            p.put("gender", identity.get("gender"));
            p.put("ageGroup", identity.get("ageGroup"));
            p.put("competitionType", identity.get("competitionType"));
            List<Object> teams = new ArrayList<>();
            for (Object t : list(roster.get("teams"))) {
                Map<String, Object> team = new LinkedHashMap<>();
                team.put("_id", idStr(JsValues.get(t, "_id")));
                copy(team, "lotNo", t);
                copy(team, "position", t);
                List<Object> players = new ArrayList<>();
                for (Object pl : list(JsValues.get(t, "players"))) {
                    Map<String, Object> player = new LinkedHashMap<>();
                    player.put("_id", idStr(JsValues.get(pl, "_id")));
                    copy(player, "lotNo", pl);
                    copy(player, "position", pl);
                    players.add(player);
                }
                team.put("players", players);
                teams.add(team);
            }
            p.put("teams", teams);
            p.put("playerWise", JsValues.truthy(roster.get("playerWise")));
            List<Object> athletes = new ArrayList<>();
            for (Object a : list(roster.get("athletes"))) {
                Map<String, Object> athlete = new LinkedHashMap<>();
                athlete.put("_id", idStr(JsValues.get(a, "_id")));
                athlete.put("team", idStr(JsValues.get(JsValues.get(a, "team"), "_id")));
                copy(athlete, "lotNo", a);
                copy(athlete, "position", a);
                athletes.add(athlete);
            }
            p.put("athletes", athletes);
            p.put("updatedByName", JsValues.truthy(actor.name()) ? actor.name() : "");
            p.put("updatedByRole", JsValues.truthy(actor.role()) ? actor.role() : "");
            p.put("timestamp", com.mallakhamb.platform.json.JsJson.isoString(clock.millis()));
            publisher.toRooms(
                    com.mallakhamb.realtime.api.Rooms.scoringRoomIds(
                            str(identity.get("gender")),
                            str(identity.get("ageGroup")),
                            str(identity.get("competitionType"))),
                    "performance_order_updated",
                    p);
        } catch (RuntimeException e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Failed to broadcast performance order update");
        }
    }

    /** {@code out[key] = src[key]}: a missing key stays out, a stored null is kept. */
    private static void copy(Map<String, Object> out, String key, @Nullable Object src) {
        if (src instanceof Map<?, ?> m && m.containsKey(key)) {
            out.put(key, m.get(key));
        }
    }

    private static @Nullable String raw(@Nullable Object v) {
        return v == null ? null : JsValues.string(v);
    }

    /** The caller, for the audit fields: {@code { id, name, role }}. */
    public record Actor(@Nullable Object id, String name, String role) {}

    /** {@code buildIdentity}, its ValidationError as the API's. */
    public static Map<String, Object> identity(@Nullable Object competitionId, Map<String, ?> filters) {
        try {
            return RunningOrder.buildIdentity(competitionId, filters);
        } catch (JsValidationError e) {
            throw invalid(Objects.requireNonNull(e.getMessage()));
        }
    }

    private static boolean playerWise(Map<String, Object> identity) {
        Object type = identity.get("competitionType");
        return "competition_2".equals(type) || "competition_3".equals(type);
    }

    /** {@code assertJudgeMaySequence(judgeUser, identity, preloadedAssignments)}. */
    public void assertJudgeMaySequence(
            Map<String, Object> judge, Map<String, Object> identity, List<Map<String, Object>> preloaded) {
        List<? extends Map<String, Object>> assignments = preloaded;
        if (preloaded.isEmpty()) {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("judgeAccount", judge.get("_id"));
            q.put("competition", identity.get("competition"));
            q.put("isActive", Map.of("$ne", false));
            assignments = compat.find(mongo.getDb(), "Judge", q, null);
        }
        for (Map<String, Object> a : assignments) {
            if (!SEQUENCE_JUDGE_TYPES.contains(a.get("judgeType"))
                    || !Objects.equals(a.get("gender"), identity.get("gender"))
                    || !Objects.equals(a.get("ageGroup"), identity.get("ageGroup"))
                    || !idStr(a.get("competition")).equals(idStr(identity.get("competition")))) {
                continue;
            }
            List<?> types = a.get("competitionTypes") instanceof List<?> l ? l : List.of();
            if (types.isEmpty() || types.contains(identity.get("competitionType"))) {
                return;
            }
        }
        throw ApiException.of(
                ErrorCode.AUTHORIZATION_ERROR,
                "Only the Senior Judge or Scorer assigned to this category can set its running order",
                Map.of());
    }

    private @Nullable Document find(Map<String, Object> identity) {
        return compat.findOne(mongo.getDb(), MODEL, identity, null);
    }

    private @Nullable Document upsert(Map<String, Object> identity, Map<String, Object> updates) {
        Map<String, Object> update = new LinkedHashMap<>();
        update.put("$set", updates);
        update.put("$setOnInsert", new LinkedHashMap<>(identity));
        return compat.findOneAndUpsert(mongo.getDb(), MODEL, identity, update);
    }

    /** {@code getOrderedRoster(competitionId, filters)}: the category's teams and athletes in running order. */
    public Map<String, Object> roster(@Nullable Object competitionId, Map<String, ?> filters) {
        Map<String, Object> identity = identity(competitionId, filters);
        Document order = find(identity);
        List<Map<String, Object>> rows = submitted.submitted(
                competitionId,
                new SubmittedTeams.Filters(
                        identity.get("gender"), identity.get("ageGroup"), identity.get("competitionType"), null));
        boolean playerWise = playerWise(identity);

        Map<String, Object> teamPositions = new HashMap<>();
        Map<String, @Nullable Object> teamLots = new HashMap<>();
        for (Object e : list(order == null ? null : order.get("teamOrder"))) {
            teamPositions.put(idStr(JsValues.get(e, "team")), JsValues.get(e, "position"));
            teamLots.put(idStr(JsValues.get(e, "team")), JsValues.get(e, "lotNo"));
        }
        Map<String, Map<String, @Nullable Object>> athleteSlots = new HashMap<>();
        for (Object e : playerWise ? list(order == null ? null : order.get("athleteOrder")) : List.of()) {
            athleteSlots.put(idStr(JsValues.get(e, "player")), slot(e));
        }
        Map<String, Map<String, Map<String, @Nullable Object>>> byTeam = new HashMap<>();
        for (Object e : playerWise ? List.of() : list(order == null ? null : order.get("playerOrders"))) {
            Map<String, Map<String, @Nullable Object>> byPlayer = new HashMap<>();
            for (Object p : list(JsValues.get(e, "players"))) {
                byPlayer.put(idStr(JsValues.get(p, "player")), slot(p));
            }
            byTeam.put(idStr(JsValues.get(e, "team")), byPlayer);
        }

        List<Object> teams = new ArrayList<>();
        for (Map<String, Object> team : rows) {
            String teamId = idStr(team.get("_id"));
            Map<String, Map<String, @Nullable Object>> playerOrder = byTeam.get(teamId);
            List<Object> players = new ArrayList<>();
            for (Object o : list(team.get("players"))) {
                Map<?, ?> entry = (Map<?, ?>) o;
                Object player = entry.get("player");
                if (!JsValues.truthy(player)
                        || !Objects.equals(entry.get("gender"), identity.get("gender"))
                        || !ageMatches(entry.get("ageGroup"), identity.get("ageGroup"))
                        || !Eligibility.entryInCompetition(entry, identity.get("competitionType"), null)) {
                    continue;
                }
                Object playerId = player instanceof ObjectId
                        ? player
                        : JsValues.get(player, "_id"); // a bare id's `_id` is itself
                Map<String, @Nullable Object> stored = playerWise
                        ? athleteSlots.get(idStr(playerId))
                        : playerOrder == null ? null : playerOrder.get(idStr(playerId));
                Map<String, Object> row = new LinkedHashMap<>();
                putDefined(row, "_id", playerId);
                row.put(
                        "name",
                        (str(JsValues.get(player, "firstName")) + " " + str(JsValues.get(player, "lastName"))).strip());
                putDefined(row, "gender", entry.get("gender"));
                putDefined(row, "ageGroup", entry.get("ageGroup"));
                row.put("apparatus", JsValues.truthy(entry.get("apparatus")) ? entry.get("apparatus") : Map.of());
                row.put("isFinalized", JsValues.truthy(entry.get("isFinalized")));
                row.put("lotNo", stored == null ? null : stored.get("lotNo"));
                row.put("position", stored == null ? null : stored.get("position"));
                players.add(row);
            }
            // A final's lots run across every team, so only Competition I numbers inside a team
            if (!playerWise) {
                fillLateLots(players, (a, b) -> nameOrder(a, b));
            }
            Object coach = team.get("coach");
            Map<String, Object> row = new LinkedHashMap<>();
            putDefined(row, "_id", team.get("_id"));
            putDefined(row, "name", team.get("name"));
            // when the team entered: submitted, or paid by webhook alone
            Object entered =
                    JsValues.truthy(team.get("submittedAt")) ? team.get("submittedAt") : team.get("paymentVerifiedAt");
            row.put("submittedAt", JsValues.truthy(entered) ? entered : null);
            Object coachName = JsValues.get(coach, "name");
            row.put("coachName", JsValues.truthy(coachName) ? coachName : fullName(coach));
            row.put("lotNo", teamLots.get(teamId));
            row.put("position", teamPositions.containsKey(teamId) ? teamPositions.get(teamId) : null);
            row.put("players", sort(players, RunningOrders::byLot));
            row.put("playerCount", players.size());
            teams.add(row);
        }
        // Competition I: a team entered after the draw runs after the drawn ones, in arrival order
        if (!playerWise) {
            fillLateLots(teams, (a, b) -> {
                double d = timeOf(JsValues.get(a, "submittedAt")) - timeOf(JsValues.get(b, "submittedAt"));
                return d != 0 && !Double.isNaN(d) ? d : nameOrder(a, b);
            });
        }
        List<Object> sortedTeams = sort(teams, RunningOrders::byLot);
        List<Object> athletes = new ArrayList<>();
        if (playerWise) {
            List<Object> flat = new ArrayList<>();
            for (Object t : sortedTeams) {
                Map<String, Object> ref = new LinkedHashMap<>();
                putDefined(ref, "_id", JsValues.get(t, "_id"));
                putDefined(ref, "name", JsValues.get(t, "name"));
                for (Object p : list(JsValues.get(t, "players"))) {
                    Map<String, Object> a = new LinkedHashMap<>(asMap(p));
                    a.put("team", ref);
                    a.put("arrivedAt", JsValues.get(t, "submittedAt"));
                    flat.add(a);
                }
            }
            fillLateLots(flat, (a, b) -> {
                double d = timeOf(JsValues.get(a, "arrivedAt")) - timeOf(JsValues.get(b, "arrivedAt"));
                return d != 0 && !Double.isNaN(d) ? d : nameOrder(a, b);
            });
            athletes = sort(flat, RunningOrders::byLot);
        }
        Map<String, Object> out = new LinkedHashMap<>(identity);
        out.put("playerWise", playerWise);
        out.put("athletes", athletes);
        out.put("lotsDrawnAt", orNull(order, "lotsDrawnAt"));
        out.put("lotsDrawnByName", orEmpty(order, "lotsDrawnByName"));
        out.put("updatedAt", orNull(order, "updatedAt"));
        out.put("updatedByName", orEmpty(order, "updatedByName"));
        out.put("updatedByRole", orEmpty(order, "updatedByRole"));
        out.put("hasOrder", order != null);
        out.put("teams", sortedTeams);
        return out;
    }

    /** {@code drawLots(competitionId, filters, actor, { includePlayers })}. */
    public Map<String, Object> drawLots(
            @Nullable Object competitionId, Map<String, ?> filters, Actor actor, boolean includePlayers) {
        Map<String, Object> identity = identity(competitionId, filters);
        Map<String, Object> roster = roster(competitionId, filters);
        List<?> teams = list(roster.get("teams"));
        if (teams.isEmpty()) {
            throw notFound("Submitted teams for this category");
        }
        Date now = new Date(clock.millis());
        Map<String, Object> updates = new LinkedHashMap<>();
        if (Boolean.TRUE.equals(roster.get("playerWise"))) {
            List<?> athletes = list(roster.get("athletes"));
            if (athletes.isEmpty()) {
                throw notFound("Finalists for this category");
            }
            List<Object> athleteOrder = new ArrayList<>();
            List<Object> shuffled = shuffle(athletes);
            for (int i = 0; i < shuffled.size(); i++) {
                Object a = shuffled.get(i);
                Object team = JsValues.get(JsValues.get(a, "team"), "_id");
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("player", JsValues.get(a, "_id"));
                e.put("team", JsValues.truthy(team) ? team : null);
                e.put("lotNo", i + 1);
                e.put("position", i);
                athleteOrder.add(e);
            }
            updates.put("athleteOrder", athleteOrder);
            updates.put("teamOrder", List.of());
            updates.put("playerOrders", List.of());
        } else {
            List<Object> shuffledTeams = shuffle(teams);
            List<Object> teamOrder = new ArrayList<>();
            for (int i = 0; i < shuffledTeams.size(); i++) {
                Map<String, Object> e = new LinkedHashMap<>();
                e.put("team", JsValues.get(shuffledTeams.get(i), "_id"));
                e.put("lotNo", i + 1);
                e.put("position", i);
                teamOrder.add(e);
            }
            Object playerOrders;
            if (includePlayers) {
                List<Object> orders = new ArrayList<>();
                for (Object team : shuffledTeams) {
                    List<?> players = list(JsValues.get(team, "players"));
                    if (players.isEmpty()) {
                        continue;
                    }
                    List<Object> shuffled = shuffle(players);
                    List<Object> slots = new ArrayList<>();
                    for (int i = 0; i < shuffled.size(); i++) {
                        Map<String, Object> e = new LinkedHashMap<>();
                        e.put("player", JsValues.get(shuffled.get(i), "_id"));
                        e.put("lotNo", i + 1);
                        e.put("position", i);
                        slots.add(e);
                    }
                    Map<String, Object> e = new LinkedHashMap<>();
                    e.put("team", JsValues.get(team, "_id"));
                    e.put("players", slots);
                    orders.add(e);
                }
                playerOrders = orders;
            } else {
                // a team-only redraw keeps the panel's hand-set athlete order
                Document existing = find(identity);
                playerOrders = existing != null && JsValues.truthy(existing.get("playerOrders"))
                        ? existing.get("playerOrders")
                        : List.of();
            }
            updates.put("teamOrder", teamOrder);
            updates.put("playerOrders", playerOrders);
        }
        updates.put("lotsDrawnAt", now);
        updates.put("lotsDrawnBy", JsValues.truthy(actor.id()) ? actor.id() : null);
        updates.put("lotsDrawnByName", actor.name());
        stamp(updates, actor);
        Document saved = upsert(identity, updates);
        Map<String, Object> result = roster(competitionId, filters);
        broadcast(identity, "lots_drawn", result, actor, null);
        putDefined(result, "_id", saved == null ? null : saved.get("_id"));
        return result;
    }

    /** {@code setTeamOrder(competitionId, filters, teamIds, actor)}. */
    public Map<String, Object> setTeamOrder(
            @Nullable Object competitionId, Map<String, ?> filters, @Nullable Object teamIds, Actor actor) {
        Map<String, Object> identity = identity(competitionId, filters);
        if (playerWise(identity)) {
            throw invalid("A final runs player-wise: set the order of its athletes, not of teams");
        }
        if (!(teamIds instanceof List<?> ids) || ids.isEmpty()) {
            throw invalid("teamIds must be a non-empty array");
        }
        Map<String, Object> roster = roster(competitionId, filters);
        List<String> all = ids(list(roster.get("teams")));
        List<String> order = fullOrder(ids, all, "Team %s is not registered in this category");
        Document existing = find(identity);
        Map<String, @Nullable Object> lots = new HashMap<>();
        for (Object e : list(existing == null ? null : existing.get("teamOrder"))) {
            lots.put(idStr(JsValues.get(e, "team")), JsValues.get(e, "lotNo"));
        }
        List<Object> teamOrder = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("team", order.get(i));
            e.put("lotNo", lots.get(order.get(i)));
            e.put("position", i);
            teamOrder.add(e);
        }
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put("teamOrder", teamOrder);
        stamp(updates, actor);
        upsert(identity, updates);
        Map<String, Object> result = roster(competitionId, filters);
        broadcast(identity, "team_order", result, actor, null);
        return result;
    }

    /** {@code setPlayerOrder(competitionId, filters, teamId, playerIds, actor)}; a final's whole order when player-wise. */
    public Map<String, Object> setPlayerOrder(
            @Nullable Object competitionId,
            Map<String, ?> filters,
            @Nullable Object teamId,
            @Nullable Object playerIds,
            Actor actor) {
        Map<String, Object> identity = identity(competitionId, filters);
        if (playerWise(identity)) {
            return setAthleteOrder(competitionId, filters, playerIds, actor);
        }
        if (!JsValues.truthy(teamId)) {
            throw invalid("teamId is required");
        }
        if (!(playerIds instanceof List<?> ids) || ids.isEmpty()) {
            throw invalid("playerIds must be a non-empty array");
        }
        Map<String, Object> roster = roster(competitionId, filters);
        Object team = null;
        for (Object t : list(roster.get("teams"))) {
            if (idStr(JsValues.get(t, "_id")).equals(idStr(teamId))) {
                team = t;
                break;
            }
        }
        if (team == null) {
            throw notFound("Team in this category");
        }
        List<String> order = fullOrder(
                ids, ids(list(JsValues.get(team, "players"))), "Player %s is not on this team in this category");
        Document existing = find(identity);
        List<?> existingOrders = list(existing == null ? null : existing.get("playerOrders"));
        Map<String, @Nullable Object> lots = new HashMap<>();
        for (Object e : existingOrders) {
            if (idStr(JsValues.get(e, "team")).equals(idStr(teamId))) {
                for (Object p : list(JsValues.get(e, "players"))) {
                    lots.put(idStr(JsValues.get(p, "player")), JsValues.get(p, "lotNo"));
                }
                break;
            }
        }
        List<Object> players = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("player", order.get(i));
            e.put("lotNo", lots.get(order.get(i)));
            e.put("position", i);
            players.add(e);
        }
        List<Object> playerOrders = new ArrayList<>();
        for (Object e : existingOrders) {
            if (!idStr(JsValues.get(e, "team")).equals(idStr(teamId))) {
                playerOrders.add(e);
            }
        }
        Map<String, Object> mine = new LinkedHashMap<>();
        mine.put("team", teamId);
        mine.put("players", players);
        playerOrders.add(mine);
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put("playerOrders", playerOrders);
        stamp(updates, actor);
        upsert(identity, updates);
        Map<String, Object> result = roster(competitionId, filters);
        broadcast(identity, "player_order", result, actor, idStr(teamId));
        return result;
    }

    /** {@code setAthleteOrder}: a final's one flat order; lot numbers stay with the athlete who drew them. */
    private Map<String, Object> setAthleteOrder(
            @Nullable Object competitionId, Map<String, ?> filters, @Nullable Object playerIds, Actor actor) {
        Map<String, Object> identity = identity(competitionId, filters);
        if (!(playerIds instanceof List<?> ids) || ids.isEmpty()) {
            throw invalid("playerIds must be a non-empty array");
        }
        Map<String, Object> roster = roster(competitionId, filters);
        Map<String, @Nullable Object> teamOf = new LinkedHashMap<>();
        for (Object a : list(roster.get("athletes"))) {
            Object team = JsValues.get(JsValues.get(a, "team"), "_id");
            teamOf.put(idStr(JsValues.get(a, "_id")), JsValues.truthy(team) ? team : null);
        }
        List<String> order =
                fullOrder(ids, new ArrayList<>(teamOf.keySet()), "Player %s is not a finalist in this category");
        Document existing = find(identity);
        Map<String, @Nullable Object> lots = new HashMap<>();
        for (Object e : list(existing == null ? null : existing.get("athleteOrder"))) {
            lots.put(idStr(JsValues.get(e, "player")), JsValues.get(e, "lotNo"));
        }
        List<Object> athleteOrder = new ArrayList<>();
        for (int i = 0; i < order.size(); i++) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("player", order.get(i));
            e.put("team", teamOf.get(order.get(i)));
            e.put("lotNo", lots.get(order.get(i)));
            e.put("position", i);
            athleteOrder.add(e);
        }
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put("athleteOrder", athleteOrder);
        stamp(updates, actor);
        upsert(identity, updates);
        Map<String, Object> result = roster(competitionId, filters);
        broadcast(identity, "player_order", result, actor, null);
        return result;
    }

    /**
     * The client's order checked against the roster (an unknown or repeated id is refused, never skipped), then every
     * id it left out, at the end.
     */
    private static List<String> fullOrder(List<?> sent, List<String> known, String unknownMessage) {
        Set<String> knownSet = Set.copyOf(known);
        Set<String> seen = new LinkedHashSet<>();
        for (Object raw : sent) {
            String id = idStr(raw);
            if (!knownSet.contains(id)) {
                throw invalid(unknownMessage.formatted(id));
            }
            if (!seen.add(id)) {
                throw invalid(unknownMessage.substring(0, unknownMessage.indexOf(' ')) + " " + id
                        + " appears more than once in the order");
            }
        }
        List<String> out = new ArrayList<>(seen);
        for (String id : known) {
            if (!seen.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    private static void stamp(Map<String, Object> updates, Actor actor) {
        updates.put("updatedBy", JsValues.truthy(actor.id()) ? actor.id() : null);
        updates.put("updatedByRole", actor.role());
        updates.put("updatedByName", actor.name());
    }

    /** {@code secureShuffle(items)}: Fisher-Yates over a cryptographic source; the input is not changed. */
    static List<Object> shuffle(List<?> items) {
        List<Object> out = new ArrayList<>(items);
        for (int i = out.size() - 1; i > 0; i--) {
            Collections.swap(out, i, RandomInts.randomInt(0, i + 1));
        }
        return out;
    }

    /** {@code byLot(r)}: rows with no stored position follow by lot, then name. */
    private static String byLot(@Nullable Object r) {
        Object lot = JsValues.get(r, "lotNo");
        String n = lot instanceof Number x ? JsNumber.toString(x.doubleValue()) : "1000000000";
        return "0".repeat(Math.max(0, 10 - n.length())) + n + JsValues.string(JsValues.get(r, "name"));
    }

    private static double nameOrder(@Nullable Object a, @Nullable Object b) {
        return LocaleCompare.compare(
                JsValues.string(JsValues.get(a, "name")), JsValues.string(JsValues.get(b, "name")));
    }

    /** {@code timeOf(d)}: epoch millis of a date, Infinity when there is none. */
    private static double timeOf(@Nullable Object d) {
        return d instanceof Date date && date.getTime() != 0 ? date.getTime() : Double.POSITIVE_INFINITY;
    }

    /**
     * {@code fillLateLots(rows, arrival)}: once lots are drawn, a row with no lot (entered later) takes the next
     * numbers after the highest drawn lot, in arrival order; mutates {@code rows}.
     */
    private static void fillLateLots(List<?> rows, JsSort.Comparator<Object> arrival) {
        double next = Double.NEGATIVE_INFINITY;
        List<Map<String, Object>> late = new ArrayList<>();
        for (Object r : rows) {
            @SuppressWarnings("unchecked")
            Map<String, Object> row = (Map<String, Object>) r;
            if (row.get("lotNo") instanceof Number n) {
                next = Math.max(next, n.doubleValue());
            } else {
                late.add(row);
            }
        }
        if (next == Double.NEGATIVE_INFINITY) {
            return;
        }
        JsSort.sort(late, (a, b) -> arrival.compare(a, b));
        for (Map<String, Object> row : late) {
            next += 1;
            row.put("lotNo", (int) next);
            row.put("lateLot", true);
        }
    }

    private static List<Object> sort(List<Object> rows, Function<@Nullable Object, @Nullable Object> fallback) {
        return RunningOrder.sortByStoredPosition(rows, fallback, LocaleCompare.comparator());
    }

    private static List<String> ids(List<?> rows) {
        List<String> out = new ArrayList<>();
        rows.forEach(r -> out.add(idStr(JsValues.get(r, "_id"))));
        return out;
    }

    private static Map<String, @Nullable Object> slot(@Nullable Object e) {
        Map<String, @Nullable Object> s = new HashMap<>();
        s.put("position", JsValues.get(e, "position"));
        s.put("lotNo", JsValues.get(e, "lotNo"));
        return s;
    }

    /** category.util.js {@code ageMatches(entryAgeGroup, categoryAgeGroup)}. */
    private static boolean ageMatches(@Nullable Object entry, @Nullable Object category) {
        return !JsValues.truthy(category) || Eligibility.ALL_AGES.equals(category) || Objects.equals(entry, category);
    }

    /** user-projection.util.js {@code fullName(doc)}. */
    private static String fullName(@Nullable Object doc) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            Object v = JsValues.get(doc, k);
            if (JsValues.truthy(v)) {
                parts.add(JsValues.string(v));
            }
        }
        return String.join(" ", parts).strip();
    }

    /** {@code `${x || ''}`}. */
    private static String str(@Nullable Object v) {
        return JsValues.truthy(v) ? JsValues.string(v) : "";
    }

    private static @Nullable Object orNull(@Nullable Document doc, String key) {
        Object v = doc == null ? null : doc.get(key);
        return JsValues.truthy(v) ? v : null;
    }

    private static Object orEmpty(@Nullable Document doc, String key) {
        Object v = doc == null ? null : doc.get(key);
        return v != null && JsValues.truthy(v) ? v : "";
    }

    /** JSON leaves an undefined value out. */
    private static void putDefined(Map<String, Object> row, String key, @Nullable Object value) {
        if (value != null) {
            row.put(key, value);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object o) {
        return (Map<String, Object>) o;
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    /** objectid.util.js {@code idStr(value)}. */
    private static String idStr(@Nullable Object value) {
        if (value == null) {
            return "";
        }
        Object id = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return JsValues.string(id);
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException notFound(String resource) {
        return ApiException.of(ErrorCode.NOT_FOUND, resource + " not found", Map.of());
    }
}
