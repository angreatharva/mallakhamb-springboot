package com.mallakhamb.modules.registration.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.engines.js.Js;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.team.TeamChampionship;
import com.mallakhamb.kernel.vocabulary.AgeGroup;
import com.mallakhamb.kernel.vocabulary.Apparatus;
import com.mallakhamb.platform.audit.Corrections;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.text.LocaleCompare;
import com.mongodb.client.model.UpdateOptions;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * entries-admin.service.js: the Super Admin's view of a team's entry in a meet, the athlete corrections (the COP age
 * rule and the squad size apply, each overridable with a reason), the status correction and money recorded by hand.
 * Every write goes by team ({@code arrayFilters}) and is recorded as a correction.
 */
@Service
public class EntriesAdmin {

    private static final String MODEL = "Competition";
    private static final List<String> GENDERS = List.of("Male", "Female");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Corrections corrections;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public EntriesAdmin(
            MongoTemplate mongo,
            MongooseCompat compat,
            Corrections corrections,
            RulebookRegistry rulebooks,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.corrections = corrections;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static ApiException notFound(String what) {
        return ApiException.of(ErrorCode.NOT_FOUND, what + " not found", Map.of());
    }

    private static ApiException rule(String message, Map<String, ?> details) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, details);
    }

    /** {@code same(a, b)}: the ids (or the documents' ids) as strings. */
    private static boolean same(@Nullable Object a, @Nullable Object b) {
        return idText(a).equals(idText(b));
    }

    private static String idText(@Nullable Object v) {
        Object id = JsValues.get(v, "_id");
        return JsValues.string(JsValues.truthy(id) ? id : v);
    }

    /** This service's {@code personName}: first and last name, else 'Athlete'. */
    private static String personName(@Nullable Map<String, ?> p) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (p != null && JsValues.truthy(p.get(k))) {
                parts.add(JsValues.string(p.get(k)));
            }
        }
        return parts.isEmpty() ? "Athlete" : String.join(" ", parts);
    }

    private static ObjectId oid(Object v) {
        return new ObjectId(JsValues.string(v));
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static String groupLabel(@Nullable Object group, Map<String, ?> meet) {
        return Eligibility.ageGroupLabel(group, Eligibility.customAgeGroupsOf(meet));
    }

    private Document meet(Object competitionId) {
        if (!ObjectId.isValid(JsValues.string(competitionId))) {
            throw invalid("Invalid competition id");
        }
        Document meet = compat.findOne(
                mongo.getDb(), MODEL, Map.of("_id", competitionId, "isDeleted", new Document("$ne", true)), null);
        if (meet == null) {
            throw notFound("Competition");
        }
        return meet;
    }

    private static Map<?, ?> registration(Map<String, ?> meet, Object teamId) {
        for (Object r : list(meet.get("registeredTeams"))) {
            if (r instanceof Map<?, ?> m && same(m.get("team"), teamId)) {
                return m;
            }
        }
        throw notFound("This team has no entry in this competition");
    }

    private static @Nullable Map<?, ?> squadEntry(Map<?, ?> reg, @Nullable Object playerId) {
        for (Object p : list(reg.get("players"))) {
            if (p instanceof Map<?, ?> m && same(m.get("player"), playerId)) {
                return m;
            }
        }
        return null;
    }

    private @Nullable Document teamName(Object teamId) {
        return compat.findOne(mongo.getDb(), "Team", Map.of("_id", teamId), "name");
    }

    private static @Nullable String nameOf(@Nullable Document team) {
        return team != null && JsValues.truthy(team.get("name")) ? JsValues.string(team.get("name")) : null;
    }

    /** {@code teams(competitionId)}: the teams entered, by name, for the picker. */
    public List<Map<String, Object>> teams(Object competitionId) {
        Document meet = meet(competitionId);
        List<Object> ids = new ArrayList<>();
        for (Object r : list(meet.get("registeredTeams"))) {
            ids.add(JsValues.get(r, "team"));
        }
        Map<String, Object> names = new HashMap<>();
        for (Document t : compat.find(mongo.getDb(), "Team", Map.of("_id", Map.of("$in", ids)), "name")) {
            names.put(JsValues.string(t.get("_id")), t.get("name"));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object r : list(meet.get("registeredTeams"))) {
            Map<String, Object> row = new LinkedHashMap<>();
            Object team = JsValues.get(r, "team");
            Object name = names.get(JsValues.string(team));
            row.put("_id", team);
            row.put("name", JsValues.truthy(name) ? name : "Unknown team");
            row.put("players", list(JsValues.get(r, "players")).size());
            row.put("isSubmitted", JsValues.truthy(JsValues.get(r, "isSubmitted")));
            Object status = JsValues.get(r, "paymentStatus");
            row.put("paymentStatus", JsValues.truthy(status) ? status : null);
            out.add(row);
        }
        out.sort(Comparator.comparing(
                (Map<String, Object> m) -> JsValues.string(m.get("name")), LocaleCompare::compare));
        return out;
    }

    private Map<String, Object> checkAge(@Nullable Object dateOfBirth, Object gender, Object ageGroup, Object meet) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("dateOfBirth", dateOfBirth);
        args.put("gender", gender);
        args.put("ageGroup", ageGroup);
        args.put("competition", meet);
        return Eligibility.checkAgeGroup(
                rulebooks.current(),
                args,
                clock.instant().atZone(ZoneOffset.UTC).getYear());
    }

    /** {@code entry(competitionId, teamId)}: the team's entry with every athlete, and what the meet allows. */
    public Map<String, Object> entry(Object competitionId, Object teamId) {
        Document meet = meet(competitionId);
        Map<?, ?> reg = registration(meet, teamId);
        List<Object> playerIds = new ArrayList<>();
        for (Object p : list(reg.get("players"))) {
            playerIds.add(JsValues.get(p, "player"));
        }
        Map<String, Document> people = new HashMap<>();
        for (Document p : compat.find(
                mongo.getDb(),
                "Player",
                Map.of("_id", Map.of("$in", playerIds)),
                "firstName lastName loginId dateOfBirth")) {
            people.put(JsValues.string(p.get("_id")), p);
        }
        Set<String> scored = new HashSet<>();
        for (Document s : compat.find(
                mongo.getDb(),
                "Score",
                Map.of("competition", meet.get("_id"), "teamId", oid(teamId)),
                "playerScores.playerId")) {
            for (Object row : list(s.get("playerScores"))) {
                scored.add(JsValues.string(JsValues.get(row, "playerId")));
            }
        }
        Document team = teamName(teamId);
        List<Document> transactions = compat.find(
                mongo.getDb(),
                "Transaction",
                Map.of("competition", meet.get("_id"), "team", oid(teamId)),
                null,
                new Document("createdAt", -1),
                0,
                50);
        Map<String, Object> competition = new LinkedHashMap<>();
        competition.put("_id", meet.get("_id"));
        competition.put("name", meet.get("name"));
        competition.put("maxTeamSize", or(meet.get("maxTeamSize"), null));
        competition.put("competitionTypes", or(meet.get("competitionTypes"), List.of()));
        competition.put("ageGroups", or(meet.get("ageGroups"), List.of()));
        competition.put("customAgeGroups", or(meet.get("customAgeGroups"), List.of()));
        competition.put("apparatusByGender", or(meet.get("apparatusByGender"), null));
        competition.put("playerFee", meet.get("playerFee"));
        Map<String, Object> teamCard = new LinkedHashMap<>();
        teamCard.put("_id", teamId);
        teamCard.put("name", Objects.requireNonNullElse(nameOf(team), "Unknown team"));
        List<Map<String, Object>> players = new ArrayList<>();
        for (Object p : list(reg.get("players"))) {
            Object playerId = JsValues.get(p, "player");
            Document person = people.get(JsValues.string(playerId));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("player", playerId);
            row.put("name", personName(person));
            row.put("loginId", person != null ? or(person.get("loginId"), null) : null);
            row.put("gender", JsValues.get(p, "gender"));
            row.put("ageGroup", JsValues.get(p, "ageGroup"));
            row.put("apparatus", SquadApparatus.canonical(JsValues.get(p, "apparatus"), meet.get("competitionTypes")));
            row.put(
                    "ageOk",
                    checkAge(
                                    person == null ? null : person.get("dateOfBirth"),
                                    Objects.requireNonNullElse(JsValues.get(p, "gender"), ""),
                                    Objects.requireNonNullElse(JsValues.get(p, "ageGroup"), ""),
                                    meet)
                            .get("ok"));
            row.put("scored", scored.contains(JsValues.string(playerId)));
            players.add(row);
        }
        List<Map<String, Object>> money = new ArrayList<>();
        for (Document t : transactions) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", t.get("_id"));
            row.put("at", t.get("createdAt"));
            row.put("source", t.get("source"));
            row.put("type", t.get("type"));
            row.put("amount", t.get("amount"));
            row.put("paymentStatus", t.get("paymentStatus"));
            row.put("description", or(t.get("description"), null));
            row.put("kind", or(JsValues.get(t.get("metadata"), "kind"), null));
            money.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("competition", competition);
        out.put("team", teamCard);
        out.put("isSubmitted", JsValues.truthy(reg.get("isSubmitted")));
        out.put("paymentStatus", or(reg.get("paymentStatus"), null));
        out.put("paymentAmount", reg.get("paymentAmount"));
        out.put("players", players);
        out.put("transactions", money);
        return out;
    }

    /** {@code a || b}. */
    private static @Nullable Object or(@Nullable Object a, @Nullable Object b) {
        return JsValues.truthy(a) ? a : b;
    }

    private static boolean isAgeGroup(@Nullable Object value) {
        return AgeGroup.COP_BRACKETS.stream().anyMatch(a -> a.wire().equals(value))
                || Eligibility.isCustomAgeGroup(value);
    }

    /** {@code _validEntry(meet, { gender, ageGroup, apparatus })}: the canonical apparatus, else a 400. */
    private static Map<String, List<String>> validEntry(
            Map<String, ?> meet, @Nullable Object gender, @Nullable Object ageGroup, @Nullable Object apparatus) {
        if (!(gender instanceof String gs && GENDERS.contains(gs))) {
            throw invalid("Choose Male or Female");
        }
        if (!isAgeGroup(ageGroup)) {
            throw invalid("Choose an age group");
        }
        List<?> groups = list(meet.get("ageGroups"));
        boolean runs = groups.stream()
                .anyMatch(g -> Objects.equals(JsValues.get(g, "gender"), gender)
                        && Objects.equals(JsValues.get(g, "ageGroup"), ageGroup));
        // A custom group exists only where the meet runs it; a COP one wherever a meet lists none.
        if ((!groups.isEmpty() || Eligibility.isCustomAgeGroup(ageGroup)) && !runs) {
            throw invalid(groupLabel(ageGroup, meet) + " (" + gender + ") is not run at this competition");
        }
        Map<String, List<String>> canonical = SquadApparatus.canonical(apparatus, meet.get("competitionTypes"));
        for (List<String> names : canonical.values()) {
            for (String name : names) {
                if (Arrays.stream(Apparatus.values()).noneMatch(a -> a.wire().equals(name))) {
                    throw invalid("Unknown apparatus: " + name);
                }
            }
        }
        return canonical;
    }

    /** {@code _checkAge}: null when allowed, the override note when overridden, else a 422. */
    private @Nullable String checkAge(
            Map<String, ?> player, Map<String, ?> meet, Object gender, Object ageGroup, @Nullable Object override) {
        Map<String, Object> age = checkAge(player.get("dateOfBirth"), gender, ageGroup, meet);
        if (Boolean.TRUE.equals(age.get("ok"))) {
            return null;
        }
        if (!JsValues.truthy(override)) {
            throw rule(
                    personName(player) + " is " + JsValues.string(age.get("age")) + " on 31 Dec "
                            + JsValues.string(age.get("cutoffYear")) + ", " + age.get("problem")
                            + ". Tick \"allow outside the age rule\" to enter anyway.",
                    Map.of("reason", "AGE_GROUP_NOT_ALLOWED"));
        }
        return "age " + JsValues.string(age.get("age")) + " entered in " + groupLabel(ageGroup, meet) + " by override";
    }

    private boolean hasRoom(Map<String, ?> meet, Map<?, ?> reg, Object gender, Object ageGroup, @Nullable Object but) {
        return TeamChampionship.hasRoomInSquad(
                rulebooks.current(), meet.get("maxTeamSize"), list(reg.get("players")), gender, ageGroup, but);
    }

    private boolean scored(Map<String, ?> meet, Object teamId, Object playerId) {
        return compat.findOne(
                        mongo.getDb(),
                        "Score",
                        Map.of(
                                "competition",
                                Objects.requireNonNull(meet.get("_id")),
                                "teamId",
                                oid(teamId),
                                "playerScores.playerId",
                                oid(playerId)),
                        "_id")
                != null;
    }

    /** {@code registrationFilter(competitionId, teamId)}. */
    private static Document squadFilter(@Nullable Object competitionId, Object teamId) {
        return new Document("_id", competitionId)
                .append("isDeleted", new Document("$ne", true))
                .append("registeredTeams.team", oid(teamId));
    }

    private long update(Document filter, Document update, List<Document> arrayFilters) {
        Document set = update.get("$set", Document.class);
        if (set == null) {
            set = new Document();
            update.put("$set", set);
        }
        set.put("updatedAt", new Date(clock.millis()));
        return mongo.getDb()
                .getCollection("competitions")
                .updateOne(filter, update, new UpdateOptions().arrayFilters(arrayFilters))
                .getMatchedCount();
    }

    private static List<Document> byTeam(Object teamId) {
        return List.of(new Document("registration.team", oid(teamId)));
    }

    private static Map<String, Object> squadCard(
            @Nullable Object team, Object gender, Object ageGroup, @Nullable Object apparatus) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (team != null) {
            m.put("team", team);
        }
        m.put("gender", gender);
        m.put("ageGroup", ageGroup);
        m.put("apparatus", apparatus);
        return m;
    }

    private static List<String> notes(@Nullable String... notes) {
        List<String> out = new ArrayList<>();
        for (String n : notes) {
            if (n != null) {
                out.add(n);
            }
        }
        return out;
    }

    /** {@code addPlayer(actor, competitionId, teamId, body)}. */
    public Map<String, Object> addPlayer(
            Corrections.Actor actor, Object competitionId, Object teamId, Map<String, ?> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document meet = meet(competitionId);
        Map<?, ?> reg = registration(meet, teamId);
        Object playerId = body.get("playerId");
        if (!(playerId instanceof String s && ObjectId.isValid(s))) {
            throw invalid("Choose a player");
        }
        Document player = compat.findOne(mongo.getDb(), "Player", Map.of("_id", playerId), null);
        if (player == null) {
            throw notFound("Player");
        }
        for (Object r : list(meet.get("registeredTeams"))) {
            if (squadEntry((Map<?, ?>) r, player.get("_id")) != null) {
                throw rule(
                        personName(player) + " is already entered in this competition"
                                + (same(JsValues.get(r, "team"), teamId) ? "" : " for another team")
                                + ". Use \"Move a player\" to change teams.",
                        Map.of());
            }
        }
        Object gender = body.get("gender");
        Object ageGroup = body.get("ageGroup");
        Map<String, List<String>> apparatus = validEntry(meet, gender, ageGroup, body.get("apparatus"));
        String ageNote = checkAge(
                player,
                meet,
                Objects.requireNonNull(gender),
                Objects.requireNonNull(ageGroup),
                body.get("overrideAge"));
        boolean full = !hasRoom(meet, reg, gender, ageGroup, null);
        if (full && !JsValues.truthy(body.get("overrideLimit"))) {
            throw rule(
                    "The " + gender + " " + groupLabel(ageGroup, meet) + " squad is full ("
                            + JsValues.string(meet.get("maxTeamSize"))
                            + "). Tick \"allow a full squad\" to add anyway.",
                    Map.of("reason", "SQUAD_FULL"));
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("player", player.get("_id"));
        entry.put("gender", gender);
        entry.put("ageGroup", ageGroup);
        entry.put("apparatus", new Document(apparatus));
        Document pushed = compat.castPushedEntry(MODEL, "registeredTeams.players", entry);
        long matched = update(
                squadFilter(meet.get("_id"), teamId),
                new Document("$push", new Document("registeredTeams.$[registration].players", pushed)),
                byTeam(teamId));
        if (matched == 0) {
            throw notFound("This team has no entry in this competition");
        }
        corrections.record(
                actor,
                "entry",
                Objects.requireNonNull(player.get("_id")),
                "ENTRY_PLAYER_ADDED",
                personName(player),
                why,
                null,
                squadCard(JsValues.string(teamId), gender, ageGroup, apparatus),
                null,
                false,
                meet.get("_id"),
                Map.of("overrides", notes(ageNote, full ? "squad over the limit by override" : null)));
        return entry(Objects.requireNonNull(meet.get("_id")), teamId);
    }

    /** {@code removePlayer(actor, competitionId, teamId, playerId, body)}. */
    public Map<String, Object> removePlayer(
            Corrections.Actor actor, Object competitionId, Object teamId, Object playerId, Map<String, ?> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document meet = meet(competitionId);
        Map<?, ?> reg = registration(meet, teamId);
        Map<?, ?> entry = squadEntry(reg, playerId);
        if (entry == null) {
            throw notFound("Squad entry");
        }
        if (scored(meet, teamId, playerId)) {
            throw rule(
                    "This athlete already has scores here. Correct the score, or move them with \"Move a player\".",
                    Map.of());
        }
        update(
                squadFilter(meet.get("_id"), teamId),
                new Document(
                        "$pull",
                        new Document("registeredTeams.$[registration].players", new Document("player", oid(playerId)))),
                byTeam(teamId));
        Document player = compat.findOne(mongo.getDb(), "Player", Map.of("_id", playerId), "firstName lastName");
        corrections.record(
                actor,
                "entry",
                playerId,
                "ENTRY_PLAYER_REMOVED",
                personName(player),
                why,
                squadCard(
                        JsValues.string(teamId),
                        Objects.requireNonNullElse(entry.get("gender"), ""),
                        Objects.requireNonNullElse(entry.get("ageGroup"), ""),
                        entry.get("apparatus")),
                null,
                null,
                false,
                meet.get("_id"),
                Map.of());
        return entry(Objects.requireNonNull(meet.get("_id")), teamId);
    }

    private static Map<String, Object> ordered(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }

    /** {@code a ?? b}. */
    private static @Nullable Object nullish(@Nullable Object a, @Nullable Object b) {
        return a != null ? a : b;
    }

    /** {@code updatePlayer(actor, competitionId, teamId, playerId, body)}: gender, age group or apparatus. */
    public Map<String, Object> updatePlayer(
            Corrections.Actor actor, Object competitionId, Object teamId, Object playerId, Map<String, ?> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document meet = meet(competitionId);
        Map<?, ?> reg = registration(meet, teamId);
        Map<?, ?> entry = squadEntry(reg, playerId);
        if (entry == null) {
            throw notFound("Squad entry");
        }
        Object gender = nullish(body.get("gender"), entry.get("gender"));
        Object ageGroup = nullish(body.get("ageGroup"), entry.get("ageGroup"));
        Map<String, List<String>> apparatus =
                validEntry(meet, gender, ageGroup, nullish(body.get("apparatus"), entry.get("apparatus")));
        Document player = compat.findOne(mongo.getDb(), "Player", Map.of("_id", playerId), null);
        if (player == null) {
            throw notFound("Player");
        }
        boolean moved =
                !Objects.equals(gender, entry.get("gender")) || !Objects.equals(ageGroup, entry.get("ageGroup"));
        String ageNote = null;
        if (moved) {
            ageNote = checkAge(
                    player,
                    meet,
                    Objects.requireNonNull(gender),
                    Objects.requireNonNull(ageGroup),
                    body.get("overrideAge"));
            if (scored(meet, teamId, playerId)) {
                throw rule(
                        "This athlete already has scores in their current age group; their category cannot change"
                                + " now.",
                        Map.of());
            }
            if (!hasRoom(meet, reg, gender, ageGroup, playerId) && !JsValues.truthy(body.get("overrideLimit"))) {
                throw rule(
                        "The " + gender + " " + groupLabel(ageGroup, meet)
                                + " squad is full. Tick \"allow a full squad\" to move anyway.",
                        Map.of("reason", "SQUAD_FULL"));
            }
        }
        String at = "registeredTeams.$[registration].players.$[entry].";
        ObjectId entered = oid(playerId);
        update(
                squadFilter(meet.get("_id"), teamId).append("registeredTeams.players.player", entered),
                new Document(
                        "$set",
                        new Document(at + "gender", gender)
                                .append(at + "ageGroup", ageGroup)
                                .append(at + "apparatus", new Document(apparatus))),
                List.of(new Document("registration.team", oid(teamId)), new Document("entry.player", entered)));
        corrections.record(
                actor,
                "entry",
                playerId,
                "ENTRY_PLAYER_UPDATED",
                personName(player),
                why,
                squadCard(
                        null,
                        Objects.requireNonNullElse(entry.get("gender"), ""),
                        Objects.requireNonNullElse(entry.get("ageGroup"), ""),
                        SquadApparatus.canonical(entry.get("apparatus"), meet.get("competitionTypes"))),
                squadCard(null, Objects.requireNonNull(gender), Objects.requireNonNull(ageGroup), apparatus),
                null,
                false,
                meet.get("_id"),
                ordered("team", JsValues.string(teamId), "overrides", notes(ageNote)));
        return entry(Objects.requireNonNull(meet.get("_id")), teamId);
    }

    /**
     * {@code setStatus(actor, competitionId, teamId, body)}: the submitted / payment status. Reopening a submitted
     * team that has paid writes everyone in the squad into {@code paidEntries} (team-reopen.service.js
     * {@code reopenFields}), so a later submission charges only the players added after.
     */
    public Map<String, Object> setStatus(
            Corrections.Actor actor, Object competitionId, Object teamId, Map<String, ?> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document meet = meet(competitionId);
        Map<?, ?> reg = registration(meet, teamId);
        Map<String, Object> fields = new LinkedHashMap<>();
        if (body.containsKey("isSubmitted")) {
            Object v = body.get("isSubmitted");
            boolean submitted = Boolean.TRUE.equals(v) || "true".equals(v);
            fields.put("isSubmitted", submitted);
            if (submitted && !JsValues.truthy(reg.get("submittedAt"))) {
                fields.put("submittedAt", new Date(clock.millis()));
            }
        }
        if (body.containsKey("paymentStatus")) {
            Object status = body.get("paymentStatus");
            if (!(status instanceof String st
                    && List.of("pending", "completed", "failed").contains(st))) {
                throw invalid("Payment status is pending, completed or failed");
            }
            fields.put("paymentStatus", status);
        }
        if (fields.isEmpty()) {
            throw invalid("Nothing to change");
        }
        if (Boolean.FALSE.equals(fields.get("isSubmitted")) && JsValues.truthy(reg.get("isSubmitted"))) {
            if ("completed".equals(reg.get("paymentStatus"))) {
                fields.put("paidEntries", paidEntries(reg, meet));
            }
        }
        Document set = new Document();
        fields.forEach((k, v) -> set.put("registeredTeams.$[registration]." + k, v));
        update(squadFilter(meet.get("_id"), teamId), new Document("$set", set), byTeam(teamId));
        Document team = teamName(teamId);
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("isSubmitted", JsValues.truthy(reg.get("isSubmitted")));
        before.put("paymentStatus", or(reg.get("paymentStatus"), null));
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("isSubmitted", nullish(fields.get("isSubmitted"), JsValues.truthy(reg.get("isSubmitted"))));
        after.put("paymentStatus", nullish(fields.get("paymentStatus"), reg.get("paymentStatus")));
        corrections.record(
                actor,
                "entry",
                teamId,
                "ENTRY_STATUS_UPDATED",
                nameOf(team),
                why,
                before,
                after,
                null,
                false,
                meet.get("_id"),
                Map.of());
        return entry(Objects.requireNonNull(meet.get("_id")), teamId);
    }

    /**
     * team-reopen.service.js {@code reopenTeam(actor, { meet, coachId, reason, via })}: the coach's submitted entry
     * reopened ({@code reopenFields}: a paid squad stamped into {@code paidEntries}), on record as ENTRY_REOPENED.
     * {@code { paidPlayers, paidAmount }}.
     */
    public Map<String, Object> reopenTeam(
            Corrections.Actor actor, Document meet, Object coachId, String reason, String via) {
        Map<?, ?> reg = null;
        if (meet.get("registeredTeams") instanceof List<?> regs) {
            for (Object r : regs) {
                if (r instanceof Map<?, ?> m
                        && JsValues.truthy(m.get("coach"))
                        && JsValues.string(m.get("coach")).equals(JsValues.string(coachId))) {
                    reg = m;
                    break;
                }
            }
        }
        if (reg == null) {
            throw ApiException.of(
                    ErrorCode.NOT_FOUND, "This team has no entry in this competition not found", Map.of());
        }
        if (!JsValues.truthy(reg.get("isSubmitted"))) {
            throw ApiException.of(
                    ErrorCode.CONFLICT,
                    "This team is not submitted — it is already open.",
                    Map.of("reason", "NOT_SUBMITTED"));
        }
        Object teamId = Objects.requireNonNull(reg.get("team"));
        Document set = new Document("registeredTeams.$[registration].isSubmitted", false);
        List<Document> paid = null;
        if ("completed".equals(reg.get("paymentStatus"))) {
            paid = paidEntries(reg, meet);
            set.put("registeredTeams.$[registration].paidEntries", paid);
        }
        update(squadFilter(meet.get("_id"), teamId), new Document("$set", set), byTeam(teamId));
        Document team = teamName(teamId);
        Object before = reg.get("paidEntries");
        int paidPlayers =
                paid != null ? paid.size() : JsValues.truthy(before) && before instanceof List<?> l ? l.size() : 0;
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("via", via);
        extra.put("paidPlayers", paidPlayers);
        extra.put("paymentStatus", or(reg.get("paymentStatus"), null));
        corrections.record(
                actor,
                "entry",
                teamId,
                "ENTRY_REOPENED",
                nameOf(team),
                reason,
                Map.of("isSubmitted", true),
                Map.of("isSubmitted", false),
                null,
                false,
                meet.get("_id"),
                extra);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("paidPlayers", paidPlayers);
        out.put("paidAmount", reg.get("paymentAmount"));
        return out;
    }

    /** {@code paidEntriesAfterPayment(reg.players, reg.paidEntries, meet, reg.submittedAt || new Date())}, as stored. */
    private List<Document> paidEntries(Map<?, ?> reg, Document meet) {
        double now = clock.millis();
        Object submittedAt = reg.get("submittedAt");
        Object at = new Js.JsDateValue(submittedAt instanceof Date d ? d.getTime() : now);
        List<Document> out = new ArrayList<>();
        for (Object row : Fees.paidEntriesAfterPayment(reg.get("players"), reg.get("paidEntries"), meet, at, now)) {
            Map<String, Object> e = new LinkedHashMap<>();
            ((Map<?, ?>) row)
                    .forEach((k, v) ->
                            e.put(String.valueOf(k), v instanceof Js.JsDateValue jd ? new Date((long) jd.time()) : v));
            out.add(compat.castPushedEntry(MODEL, "registeredTeams.paidEntries", e));
        }
        return out;
    }

    /**
     * {@code recordMoney(actor, competitionId, teamId, body)}: a ledger line for money that moved outside the app; a
     * refund is stored negative so every total nets it out.
     */
    public Map<String, Object> recordMoney(
            Corrections.Actor actor, Object competitionId, Object teamId, Map<String, ?> body) {
        String why = Corrections.requireReason(body.get("reason"));
        Document meet = meet(competitionId);
        Map<?, ?> reg = registration(meet, teamId);
        Object kind = body.get("kind");
        boolean refund = "refund".equals(kind);
        if (!refund && !"payment".equals(kind)) {
            throw invalid("Choose payment or refund");
        }
        double amount = Js.toNumber(body.get("amount"));
        if (!Double.isFinite(amount) || amount <= 0 || amount > 10_000_000) {
            throw invalid("Enter an amount in rupees");
        }
        Document team = teamName(teamId);
        String method =
                JsStrings.trim(JsValues.truthy(body.get("method")) ? JsValues.string(body.get("method")) : "cash");
        method = method.length() > 40 ? method.substring(0, 40) : method;
        String note = JsValues.truthy(body.get("note")) ? JsValues.string(body.get("note")) : "";
        double signed = refund ? -amount : amount;
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("kind", refund ? "refund" : "manual_payment");
        metadata.put("method", method);
        metadata.put("note", note.length() > 300 ? note.substring(0, 300) : note);
        metadata.put("reason", why);
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("competition", meet.get("_id"));
        tx.put("team", oid(teamId));
        tx.put("coach", reg.get("coach"));
        tx.put("admin", oid(actor.id()));
        tx.put("recordedBy", oid(actor.id()));
        tx.put("source", "superadmin");
        tx.put("type", "other");
        tx.put("amount", signed);
        tx.put("paymentStatus", "completed");
        tx.put(
                "description",
                (refund ? "Refund to " : "Manual payment from ")
                        + Objects.requireNonNullElse(nameOf(team), "team") + " (" + method
                        + ") — recorded by the Super Admin");
        tx.put("metadata", metadata);
        Document created = compat.insertOne(mongo.getDb(), "Transaction", tx);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("amount", created.get("amount")); // the number as stored (int32 when integral), as js-bson writes it
        after.put("method", method);
        corrections.record(
                actor,
                "payment",
                Objects.requireNonNull(created.get("_id")),
                refund ? "REFUND_RECORDED" : "PAYMENT_RECORDED",
                nameOf(team),
                why,
                null,
                after,
                null,
                false,
                meet.get("_id"),
                Map.of());
        return entry(Objects.requireNonNull(meet.get("_id")), teamId);
    }
}
