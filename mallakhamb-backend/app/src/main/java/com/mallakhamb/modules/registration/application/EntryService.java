package com.mallakhamb.modules.registration.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.engines.team.TeamChampionship;
import com.mallakhamb.kernel.vocabulary.CompetitionStatus;
import com.mallakhamb.modules.registration.api.CoachInvites;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.cache.NodeCache;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.model.UpdateOptions;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * registration.service.js: a team entered in and withdrawn from a meet, an athlete added to and removed from its
 * squad, one entry and the entry list. The squad writes go by team ({@code arrayFilters}), never by position.
 */
@Service
public class EntryService {

    private static final String MODEL = "Competition";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final NodeCache cache;
    private final PlayerTeams playerTeams;
    private final RulebookRegistry rulebooks;
    private final Clock clock;

    public EntryService(
            MongoTemplate mongo,
            MongooseCompat compat,
            NodeCache cache,
            PlayerTeams playerTeams,
            RulebookRegistry rulebooks,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.cache = cache;
        this.playerTeams = playerTeams;
        this.rulebooks = rulebooks;
        this.clock = clock;
    }

    /** Who asks: the team coach's id (teamCoachOf), the user type and the user. */
    public record Actor(Object id, String type, Map<String, Object> user) {}

    private static ApiException notFound(String what, @Nullable Object id) {
        return ApiException.of(
                ErrorCode.NOT_FOUND,
                id == null ? what + " not found" : what + " with id '" + JsValues.string(id) + "' not found",
                Map.of());
    }

    private static ApiException rule(String message, Map<String, ?> details) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, details);
    }

    private static ApiException forbidden(String message) {
        return ApiException.of(ErrorCode.AUTHORIZATION_ERROR, message, Map.of());
    }

    private void forget(Object competitionId) {
        cache.delete("competition:" + JsValues.string(competitionId));
        cache.deletePattern("competitions:*");
    }

    private Map<String, Object> byId(Object competitionId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", competitionId);
        return q;
    }

    /** competitionRepository.findById(id): the live meet, else NotFoundError('Competition', id). */
    private Document live(Object competitionId) {
        Document c = compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, byId(competitionId)), null);
        if (c == null || JsValues.truthy(c.get("isDeleted"))) {
            throw notFound("Competition", competitionId);
        }
        return c;
    }

    private static List<?> entries(Map<String, ?> competition) {
        return competition.get("registeredTeams") instanceof List<?> l ? l : List.of();
    }

    /** The meet's entry for a team (compared as strings, as Node's toString does). */
    private static @Nullable Map<?, ?> entryOf(Map<String, ?> competition, Object teamId) {
        String id = JsValues.string(teamId);
        for (Object rt : entries(competition)) {
            if (rt instanceof Map<?, ?> m && id.equals(PlayerTeams.idOf(m.get("team")))) {
                return m;
            }
        }
        return null;
    }

    /**
     * registerTeam(competitionId, teamId, coachId): an upcoming meet, the coach's own active team, not yet entered;
     * the entry pushed as {@code addTeam}'s save() pushes it ({@code __v} counted), the meet answered as save()
     * leaves it.
     */
    public Map<String, Object> registerTeam(Object competitionId, Object teamId, Object coachId) {
        Document competition = live(competitionId);
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team == null || !JsValues.truthy(team.get("isActive"))) {
            throw notFound("Team", teamId);
        }
        if (!JsValues.string(team.get("coach")).equals(JsValues.string(coachId))) {
            throw rule("Coach does not own this team", Map.of());
        }
        Object status = competition.get("status");
        if (!CompetitionStatus.UPCOMING.wire().equals(status)) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("status", status);
            throw rule("Competition is not open for registration", details);
        }
        if (entryOf(competition, teamId) != null) {
            throw ApiException.of(ErrorCode.CONFLICT, "Team is already registered for this competition", Map.of());
        }
        if (!CoachInvites.mayEnter(competition, coachId)) {
            throw forbidden(CoachInvites.INVITE_ONLY_MESSAGE);
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("team", teamId);
        entry.put("coach", coachId);
        entry.put("players", List.of());
        entry.put("isSubmitted", false);
        entry.put("paymentStatus", "pending");
        entry.put("isActive", true);
        // save() of the loaded meet: the entry pushed (its document arrays defaulted), __v counted, updatedAt and the
        // defaults init filled in written; sent as built, so nothing re-casts the entry's key order
        Date now = new Date(clock.millis());
        Document cast = compat.castPushedEntry(MODEL, "registeredTeams", entry, true);
        Document set = new Document(compat.missingDefaults(MODEL, competition)).append("updatedAt", now);
        mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        new Document("_id", competition.get("_id")),
                        new Document("$push", new Document("registeredTeams", cast))
                                .append("$inc", new Document("__v", 1))
                                .append("$set", set));
        forget(competitionId);
        // the meet as save() leaves it in memory: hydrated as loaded, the entry pushed, stamped and counted
        Document loaded = new Document(competition);
        List<Object> teams = new ArrayList<>(entries(competition));
        teams.add(cast);
        loaded.put("registeredTeams", teams);
        loaded.put("updatedAt", now);
        loaded.put("__v", (competition.get("__v") instanceof Number n ? n.intValue() : 0) + 1);
        return compat.hydrated(MODEL, loaded);
    }

    /** unregisterTeam: the coach's own entry, a meet not started, not paid; the entry pulled. */
    public void unregisterTeam(Object competitionId, Object teamId, Object coachId) {
        Document competition = live(competitionId);
        Map<?, ?> registration = entryOf(competition, teamId);
        if (registration == null) {
            throw notFound("Registration", null);
        }
        if (!JsValues.string(registration.get("coach")).equals(JsValues.string(coachId))) {
            throw rule("Coach does not own this team", Map.of());
        }
        Object status = competition.get("status");
        if (!CompetitionStatus.UPCOMING.wire().equals(status)) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("status", status);
            throw rule("Cannot unregister from competition that has started", details);
        }
        if ("completed".equals(registration.get("paymentStatus"))) {
            throw rule("Cannot unregister after payment is completed. Please contact admin for refund.", Map.of());
        }
        Map<String, Object> filter = compat.notDeleted(MODEL, byId(competitionId));
        compat.findOneAndUpdate(
                mongo.getDb(),
                MODEL,
                filter,
                Map.of("$pull", Map.of("registeredTeams", Map.of("team", new ObjectId(JsValues.string(teamId))))));
        forget(competitionId);
    }

    /** validateAgeGroupAndGender: with age groups defined, the pair must be one of them. */
    private static void validateAgeGroupAndGender(Map<String, ?> competition, Object ageGroup, Object gender) {
        Object groups = competition.get("ageGroups");
        if (!(groups instanceof List<?> l) || l.isEmpty()) {
            return;
        }
        boolean valid = l.stream()
                .anyMatch(g -> Objects.equals(JsValues.get(g, "ageGroup"), ageGroup)
                        && Objects.equals(JsValues.get(g, "gender"), gender));
        if (!valid) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("ageGroup", ageGroup);
            details.put("gender", gender);
            details.put("validCombinations", groups);
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR,
                    "Invalid age group and gender combination for this competition",
                    details);
        }
    }

    /** age-eligibility.util.js assertAgeGroup: the COP rule (their own age group or a higher one), with a hint. */
    public void assertAgeGroup(
            Map<String, ?> player, @Nullable Object gender, @Nullable Object ageGroup, Map<String, ?> competition) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("dateOfBirth", player.get("dateOfBirth"));
        args.put("gender", gender);
        args.put("ageGroup", ageGroup);
        args.put("competition", competition);
        double year = clock.instant().atZone(ZoneOffset.UTC).getYear();
        Map<String, Object> result = Eligibility.checkAgeGroup(rulebooks.current(), args, year);
        if (Boolean.TRUE.equals(result.get("ok"))) {
            return;
        }
        List<Object> eligible = new ArrayList<>((List<?>) Objects.requireNonNull(result.get("eligible")));
        Object groups = competition.get("ageGroups");
        List<Object> choices = eligible;
        if (groups instanceof List<?> l && !l.isEmpty()) {
            List<Object> offered = new ArrayList<>();
            for (Object g : l) {
                if (Objects.equals(JsValues.get(g, "gender"), gender)) {
                    offered.add(JsValues.get(g, "ageGroup"));
                }
            }
            choices = eligible.stream().filter(offered::contains).toList();
        }
        Object custom = Eligibility.customAgeGroupsOf(competition);
        String hint = choices.isEmpty()
                ? "This competition runs no age group they may enter."
                : "Choose " + Eligibility.ageGroupLabel(choices.getFirst(), custom)
                        + (choices.size() > 1 ? " or higher" : "") + ".";
        String name = PlayerTeams.name(player);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("field", "ageGroup");
        details.put("reason", "AGE_GROUP_NOT_ALLOWED");
        details.put("age", result.get("age"));
        details.put("cutoffYear", result.get("cutoffYear"));
        details.put("eligible", choices);
        throw ApiException.of(
                ErrorCode.VALIDATION_ERROR,
                (name.isEmpty() ? "This player" : name) + " is " + JsValues.string(result.get("age")) + " on 31 Dec "
                        + JsValues.string(result.get("cutoffYear")) + ", " + JsValues.string(result.get("problem"))
                        + ". " + hint,
                details);
    }

    /** {@code registrationFilter} and the entry's array filter: the live meet, the team's entry. */
    private Document squadFilter(Object competitionId, Object teamId) {
        return new Document("_id", new ObjectId(JsValues.string(competitionId)))
                .append("isDeleted", new Document("$ne", true))
                .append("registeredTeams.team", new ObjectId(JsValues.string(teamId)));
    }

    private UpdateOptions byTeam(Object teamId) {
        return new UpdateOptions()
                .arrayFilters(List.of(new Document("registration.team", new ObjectId(JsValues.string(teamId)))));
    }

    /**
     * addPlayerToRegistration: the entry open and the coach's own; the player held for the team at the meet's level
     * (written even if the add is then refused), the COP age rule, then pushed into the team's squad.
     */
    public Document addPlayer(
            Object competitionId, Object teamId, Object playerId, Object ageGroup, Object gender, Actor actor) {
        Document competition = live(competitionId);
        Map<?, ?> registration = entryOf(competition, teamId);
        if (registration == null) {
            throw notFound("Team registration", null);
        }
        validateAgeGroupAndGender(competition, ageGroup, gender);
        if (JsValues.truthy(registration.get("isSubmitted"))) {
            throw rule("Cannot modify submitted registration", Map.of());
        }
        if (actor.type().equals("coach")
                && !JsValues.string(registration.get("coach")).equals(JsValues.string(actor.id()))) {
            throw forbidden("You can only change your own team's squad");
        }
        PlayerTeams.Result entered = playerTeams.ensureForEntry(
                playerId,
                teamId,
                competition.get("level"),
                new PlayerTeams.Actor(actor.id(), actor.type()),
                "squad-entry");
        assertAgeGroup(entered.player(), gender, ageGroup, competition);
        Object players = registration.get("players");
        String id = JsValues.string(playerId);
        if (players instanceof List<?> l
                && l.stream()
                        .anyMatch(p -> JsValues.truthy(JsValues.get(p, "player"))
                                && id.equals(JsValues.string(JsValues.get(p, "player"))))) {
            throw ApiException.of(ErrorCode.CONFLICT, "Player is already in this registration", Map.of());
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("player", new ObjectId(id));
        entry.put("ageGroup", ageGroup);
        entry.put("gender", gender);
        Document pushed = compat.castPushedEntry(MODEL, "registeredTeams.players", entry);
        long matched = mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        squadFilter(competitionId, teamId),
                        new Document("$push", new Document("registeredTeams.$[registration].players", pushed))
                                .append("$set", new Document("updatedAt", new Date(clock.millis()))),
                        byTeam(teamId))
                .getMatchedCount();
        if (matched == 0) {
            throw notFound("Team registration", null);
        }
        forget(competitionId);
        return Objects.requireNonNull(
                compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, byId(competitionId)), null));
    }

    /** removePlayerFromRegistration: the entry open and the coach's own; the athlete pulled from the team's squad. */
    public void removePlayer(Object competitionId, Object teamId, Object playerId, Actor actor) {
        Document competition = live(competitionId);
        Map<?, ?> registration = entryOf(competition, teamId);
        if (registration == null) {
            throw notFound("Team registration", null);
        }
        if (JsValues.truthy(registration.get("isSubmitted"))) {
            throw rule("Cannot modify submitted registration", Map.of());
        }
        if (actor.type().equals("coach")
                && !JsValues.string(registration.get("coach")).equals(JsValues.string(actor.id()))) {
            throw forbidden("You can only change your own team's squad");
        }
        mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        squadFilter(competitionId, teamId),
                        new Document(
                                        "$pull",
                                        new Document(
                                                "registeredTeams.$[registration].players",
                                                new Document("player", new ObjectId(JsValues.string(playerId)))))
                                .append("$set", new Document("updatedAt", new Date(clock.millis()))),
                        byTeam(teamId));
        forget(competitionId);
    }

    private Document populated(Object competitionId, String coachCard, String playerCard) {
        Document competition = live(competitionId);
        List<Document> one = new ArrayList<>(List.of(competition));
        compat.populate(mongo.getDb(), MODEL, one, "registeredTeams.team", "name");
        compat.populate(mongo.getDb(), MODEL, one, "registeredTeams.coach", coachCard);
        compat.populate(mongo.getDb(), MODEL, one, "registeredTeams.players.player", playerCard);
        return competition;
    }

    /**
     * getTeamRegistration: names, age group and gender only; the team's own coach, or an admin who may act on the
     * meet.
     */
    public Object teamRegistration(Object competitionId, Object teamId, Actor actor) {
        Document competition = populated(competitionId, "firstName lastName", "firstName lastName ageGroup gender");
        Map<?, ?> registration = entryOf(competition, teamId);
        if (registration == null) {
            throw notFound("Team registration", null);
        }
        Object coachId = PlayerTeams.idOf(registration.get("coach"));
        boolean allowed = actor.type().equals("coach")
                ? JsValues.string(coachId).equals(JsValues.string(actor.id()))
                : (actor.type().equals("admin") || actor.type().equals("superadmin"))
                        && CompetitionScope.mayActOnCompetition(actor.user(), actor.type(), competitionId);
        if (!allowed) {
            throw forbidden("You cannot view this team registration");
        }
        return registration;
    }

    /** getCompetitionRegistrations: every entry, a page of 1 to 200 (50 by default). */
    public Map<String, Object> registrations(Object competitionId, @Nullable Object page, @Nullable Object limit) {
        Document competition = populated(competitionId, "name email", "name email ageGroup gender");
        List<?> all = entries(competition);
        double p = Math.max(1, or(number(page), 1));
        double size = Math.min(200, Math.max(1, or(number(limit), 50)));
        int start = (int) ((p - 1) * size);
        List<Object> slice =
                new ArrayList<>(all.subList(Math.min(start, all.size()), Math.min(start + (int) size, all.size())));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("registrations", slice);
        out.put("total", all.size());
        out.put("page", p);
        out.put("pages", Math.ceil(all.size() / size));
        out.put("count", slice.size());
        return out;
    }

    // ---- the coach's squad (coach.service.js) ----------------------------------------------------------------------

    /** getCoachTeams(coachId): the coach's active teams, newest first. */
    private List<Document> coachTeams(Object coachId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("coach", coachId);
        q.put("isActive", true);
        return compat.find(mongo.getDb(), "Team", q, null, new Document("createdAt", -1), 0, 0);
    }

    /** competitionRepository.findById(id): the live meet, lean, or null. */
    private @Nullable Document meet(Object competitionId) {
        return compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, byId(competitionId)), null);
    }

    /** The meet's entry for the coach's team, found by coach. */
    private static Map<?, ?> coachEntry(Object coachId, Document competition) {
        String coach = JsValues.string(coachId);
        for (Object rt : entries(competition)) {
            if (rt instanceof Map<?, ?> m && coach.equals(JsValues.string(m.get("coach")))) {
                return m;
            }
        }
        throw notFound("Registered team for this competition", null);
    }

    /** How each squad route begins: a team of the coach's, then the live meet. */
    private Document coachMeet(Object coachId, Object competitionId) {
        if (coachTeams(coachId).isEmpty()) {
            throw notFound("Team", null);
        }
        Document competition = meet(competitionId);
        if (competition == null) {
            throw notFound("Competition", null);
        }
        return competition;
    }

    private static boolean samePlayer(Object entry, String playerId) {
        Object p = JsValues.get(entry, "player");
        return JsValues.truthy(p) && playerId.equals(JsValues.string(p));
    }

    /**
     * addPlayerToAgeGroup(coachId, competitionId, payload): the athlete's own gender, the COP age rule, the level
     * hold, the squad size; apparatus in one shape (Competition II/III the engine's, and only what the meet offers
     * this gender); a re-posted athlete moved in place.
     */
    public void coachAddPlayer(Object coachId, Object competitionId, Map<String, Object> payload) {
        coachAddPlayer(coachId, competitionId, payload, new PlayerTeams.Actor(coachId, "coach"), "squad-entry");
    }

    /** {@link #coachAddPlayer(Object, Object, Map)} with {@code { actor, via }}: who enters the player (the desk). */
    public void coachAddPlayer(
            Object coachId, Object competitionId, Map<String, Object> payload, PlayerTeams.Actor actor, String via) {
        Object playerId = Objects.requireNonNull(payload.get("playerId"));
        Object ageGroup = Objects.requireNonNull(payload.get("ageGroup"));
        Object gender = Objects.requireNonNull(payload.get("gender"));
        Document competition = coachMeet(coachId, competitionId);
        Map<?, ?> registered = coachEntry(coachId, competition);
        Document player = compat.findById(mongo.getDb(), "Player", playerId, null);
        if (player == null) {
            throw notFound("Player", null);
        }
        if (JsValues.truthy(player.get("gender")) && !Objects.equals(player.get("gender"), gender)) {
            throw ApiException.withDetailText(
                    ErrorCode.VALIDATION_ERROR,
                    JsValues.string(player.get("firstName")) + " " + JsValues.string(player.get("lastName"))
                            + " is registered as " + JsValues.string(player.get("gender"))
                            + ", so they cannot be entered as " + JsValues.string(gender),
                    "gender");
        }
        assertAgeGroup(player, gender, ageGroup, competition);
        Object teamId = Objects.requireNonNull(registered.get("team"));
        playerTeams.ensureForEntry(playerId, teamId, competition.get("level"), actor, via);
        String id = JsValues.string(playerId);
        List<?> players = registered.get("players") instanceof List<?> l ? l : List.of();
        Object previous =
                players.stream().filter(p -> samePlayer(p, id)).findFirst().orElse(null);
        if (!TeamChampionship.hasRoomInSquad(
                rulebooks.current(), competition.get("maxTeamSize"), players, gender, ageGroup, playerId)) {
            throw ApiException.withDetailText(
                    ErrorCode.VALIDATION_ERROR,
                    "This competition allows at most " + JsValues.string(competition.get("maxTeamSize"))
                            + " players per age group, and " + JsValues.string(gender) + " "
                            + JsValues.string(ageGroup) + " is full",
                    "ageGroup");
        }
        Object types = competition.get("competitionTypes");
        Map<String, List<String>> apparatus = SquadApparatus.canonical(payload.get("apparatus"), types);
        if (!JsValues.truthy(competition.get("legacyFinals"))) {
            // Competition II/III are the qualification engine's: the client's dropped, the engine's kept
            Map<String, List<String>> engine = SquadApparatus.canonical(JsValues.get(previous, "apparatus"), types);
            List<String> finals = List.of("competition_2", "competition_3");
            finals.forEach(apparatus::remove);
            for (String type : finals) {
                if (engine.containsKey(type)) {
                    apparatus.put(type, engine.get(type));
                }
            }
        }
        if (SquadApparatus.hasGenderApparatus(competition)) {
            boolean requested = !apparatus.isEmpty();
            Map<String, List<String>> kept = new LinkedHashMap<>();
            apparatus.forEach((type, list) -> {
                List<String> offered =
                        SquadApparatus.offered(rulebooks.current(), competition, type, JsValues.string(gender));
                List<String> left = list.stream().filter(offered::contains).toList();
                if (!left.isEmpty()) {
                    kept.put(type, left);
                }
            });
            apparatus = kept;
            if (requested && apparatus.isEmpty()) {
                throw ApiException.withDetailText(
                        ErrorCode.VALIDATION_ERROR,
                        "None of the selected apparatus is offered for " + JsValues.string(gender)
                                + " athletes in this competition",
                        "apparatus");
            }
        }
        Date now = new Date(clock.millis());
        var competitions = mongo.getDb().getCollection("competitions");
        ObjectId entered = new ObjectId(id);
        if (previous != null) {
            String at = "registeredTeams.$[registration].players.$[entry].";
            competitions.updateOne(
                    squadFilter(competitionId, teamId).append("registeredTeams.players.player", entered),
                    new Document(
                            "$set",
                            new Document(at + "ageGroup", ageGroup)
                                    .append(at + "gender", gender)
                                    .append(at + "apparatus", new Document(apparatus))
                                    .append("updatedAt", now)),
                    new UpdateOptions()
                            .arrayFilters(List.of(
                                    new Document("registration.team", new ObjectId(JsValues.string(teamId))),
                                    new Document("entry.player", entered))));
        } else {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("player", entered);
            entry.put("ageGroup", ageGroup);
            entry.put("gender", gender);
            entry.put("apparatus", new Document(apparatus));
            competitions.updateOne(
                    squadFilter(competitionId, teamId),
                    new Document(
                                    "$push",
                                    new Document(
                                            "registeredTeams.$[registration].players",
                                            compat.castPushedEntry(MODEL, "registeredTeams.players", entry)))
                            .append("$set", new Document("updatedAt", now)),
                    byTeam(teamId));
        }
        forget(competitionId);
    }

    /** removePlayerFromAgeGroup(coachId, competitionId, playerId): pulled from the coach's team's squad. */
    public void coachRemovePlayer(Object coachId, Object competitionId, Object playerId) {
        Document competition = coachMeet(coachId, competitionId);
        Object teamId = Objects.requireNonNull(coachEntry(coachId, competition).get("team"));
        mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        squadFilter(competitionId, teamId),
                        new Document(
                                        "$pull",
                                        new Document(
                                                "registeredTeams.$[registration].players",
                                                new Document("player", new ObjectId(JsValues.string(playerId)))))
                                .append("$set", new Document("updatedAt", new Date(clock.millis()))),
                        byTeam(teamId));
        forget(competitionId);
    }

    /**
     * searchPlayers(coachId, competitionId, query): the newest team's roster at the meet's level (never a player
     * another team holds there), the query matched literally on name, email or Player ID; 20 at most, newest first.
     */
    public List<Document> coachSearchPlayers(Object coachId, @Nullable Object competitionId, @Nullable Object query) {
        List<Document> teams = coachTeams(coachId);
        if (teams.isEmpty()) {
            return List.of();
        }
        ObjectId teamId = new ObjectId(JsValues.string(teams.getFirst().get("_id")));
        String pattern = (query == null ? "" : JsValues.string(query)).replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
        Document competition = competitionId != null && JsValues.truthy(competitionId) ? meet(competitionId) : null;
        Object level = competition == null ? null : competition.get("level");
        List<Object> and = new ArrayList<>();
        and.add(new Document("$or", List.of(new Document("team", teamId), new Document("levelTeams.team", teamId))));
        if (JsValues.truthy(level)) {
            and.add(new Document(
                    "levelTeams",
                    new Document(
                            "$not",
                            new Document(
                                    "$elemMatch",
                                    new Document("level", level).append("team", new Document("$ne", teamId))))));
        }
        List<Object> or = new ArrayList<>();
        for (String field : List.of("firstName", "lastName", "email", "loginId")) {
            or.add(new Document(field, new Document("$regex", pattern).append("$options", "i")));
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("isActive", true);
        q.put("$and", and);
        q.put("$or", or);
        return compat.find(
                mongo.getDb(), "Player", compat.notDeleted("Player", q), null, new Document("createdAt", -1), 0, 20);
    }

    /**
     * registerTeamForCompetition(teamId, competitionId, coachId): the coach's own team; an entered team answered as
     * it stands, else (invited coaches only, unless entered at the walk-in desk) the entry pushed and answered as read back.
     */
    public Map<String, Object> coachRegisterTeam(
            Object teamId, @Nullable Object competitionId, Object coachId, boolean byDesk) {
        Document team = compat.findById(mongo.getDb(), "Team", teamId, null);
        if (team == null) {
            throw notFound("Team", null);
        }
        if (!JsValues.string(team.get("coach")).equals(JsValues.string(coachId))) {
            throw forbidden("You do not have permission to register this team");
        }
        if (competitionId == null) {
            throw notFound("Competition", null);
        }
        Document competition = meet(competitionId);
        if (competition == null) {
            throw notFound("Competition", null);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("teamId", teamId);
        out.put("competitionId", competitionId);
        out.put("coachId", coachId);
        Map<?, ?> existing = entryOf(competition, teamId);
        if (existing != null) {
            out.put("status", "already_registered");
            out.put("registeredTeam", existing);
            return out;
        }
        if (!byDesk && !CoachInvites.mayEnter(competition, coachId)) {
            throw forbidden(CoachInvites.INVITE_ONLY_MESSAGE);
        }
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("team", teamId);
        entry.put("coach", coachId);
        entry.put("players", List.of());
        entry.put("isSubmitted", false);
        entry.put("paymentStatus", "pending");
        entry.put("isActive", true);
        mongo.getDb()
                .getCollection("competitions")
                .updateOne(
                        new Document("_id", competition.get("_id")).append("isDeleted", new Document("$ne", true)),
                        new Document(
                                        "$push",
                                        new Document(
                                                "registeredTeams",
                                                compat.castPushedEntry(MODEL, "registeredTeams", entry, true)))
                                .append("$set", new Document("updatedAt", new Date(clock.millis()))));
        forget(competitionId);
        out.put("status", "registered");
        out.put("registeredTeam", entryOf(Objects.requireNonNull(meet(competitionId)), teamId));
        return out;
    }

    /** coach.service.js ageIssueOf: an entry the COP age rule no longer allows, with where to move it. */
    private @Nullable Map<String, Object> ageIssue(Map<String, ?> player, Map<?, ?> entry, Map<String, ?> competition) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("dateOfBirth", player.get("dateOfBirth"));
        args.put("gender", entry.get("gender"));
        args.put("ageGroup", entry.get("ageGroup"));
        args.put("competition", competition);
        double year = clock.instant().atZone(ZoneOffset.UTC).getYear();
        Map<String, Object> result = Eligibility.checkAgeGroup(rulebooks.current(), args, year);
        if (Boolean.TRUE.equals(result.get("ok"))) {
            return null;
        }
        List<Object> offered = new ArrayList<>();
        if (competition.get("ageGroups") instanceof List<?> l) {
            for (Object g : l) {
                if (Objects.equals(JsValues.get(g, "gender"), entry.get("gender"))) {
                    offered.add(JsValues.get(g, "ageGroup"));
                }
            }
        }
        List<?> eligible = (List<?>) Objects.requireNonNull(result.get("eligible"));
        List<?> choices = offered.isEmpty()
                ? eligible
                : eligible.stream().filter(offered::contains).toList();
        String problem = JsValues.string(result.get("problem"));
        String capped =
                problem.isEmpty() ? problem : problem.substring(0, 1).toUpperCase(Locale.ROOT) + problem.substring(1);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("age", result.get("age"));
        out.put("cutoffYear", result.get("cutoffYear"));
        out.put("eligible", choices);
        out.put(
                "message",
                capped + " (" + JsValues.string(result.get("age")) + " on 31 Dec "
                        + JsValues.string(result.get("cutoffYear")) + ")"
                        + (choices.isEmpty()
                                ? ""
                                : " — move to "
                                        + Eligibility.ageGroupLabel(
                                                choices.getFirst(), Eligibility.customAgeGroupsOf(competition))
                                        + (choices.size() > 1 ? " or higher" : "")));
        return out;
    }

    private static void putDefined(Map<String, Object> out, Map<?, ?> from, String key) {
        if (from.containsKey(key)) {
            out.put(key, from.get(key));
        }
    }

    /**
     * getTeamDashboard(coachId, competitionId): the coach's entry for the meet (none: {@code team} null), each
     * athlete's details and age issue, what is paid, and the fee fields the payment page prices from.
     */
    public Map<String, Object> coachDashboard(Object coachId, Object competitionId, boolean discountEnabled) {
        List<Document> teams = coachTeams(coachId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("competitionId", competitionId);
        if (teams.isEmpty()) {
            out.put("team", null);
            out.put("totalTeams", 0);
            return out;
        }
        Document competition = meet(competitionId);
        if (competition == null) {
            throw notFound("Competition", null);
        }
        String coach = JsValues.string(coachId);
        Map<?, ?> registered = null;
        for (Object rt : entries(competition)) {
            if (rt instanceof Map<?, ?> m && coach.equals(JsValues.string(m.get("coach")))) {
                registered = m;
                break;
            }
        }
        String teamId = registered == null ? null : JsValues.string(registered.get("team"));
        Document team = teams.stream()
                .filter(t -> JsValues.string(t.get("_id")).equals(teamId))
                .findFirst()
                .orElse(null);
        if (registered == null || team == null) {
            out.put("team", null);
            out.put("totalTeams", teams.size());
            return out;
        }
        List<?> squad = registered.get("players") instanceof List<?> l ? l : List.of();
        List<Object> players = new ArrayList<>();
        if (!squad.isEmpty()) {
            List<Object> ids = new ArrayList<>();
            for (Object e : squad) {
                Object p = JsValues.get(e, "player");
                if (JsValues.truthy(p)) {
                    ids.add(p);
                }
            }
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("_id", new Document("$in", ids));
            Map<String, Document> byId = new LinkedHashMap<>();
            for (Document p : compat.find(mongo.getDb(), "Player", compat.notDeleted("Player", q), null)) {
                byId.put(JsValues.string(p.get("_id")), p);
            }
            for (Object e : squad) {
                Map<?, ?> entry = (Map<?, ?>) e;
                Document p = byId.get(JsValues.string(entry.get("player")));
                if (p == null) {
                    continue; // a squad place pointing at a deleted athlete
                }
                Map<String, Object> details = new LinkedHashMap<>();
                for (String k : List.of("_id", "firstName", "lastName", "email", "dateOfBirth", "gender")) {
                    putDefined(details, p, k);
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("player", details);
                putDefined(row, entry, "ageGroup");
                putDefined(row, entry, "gender");
                putDefined(row, entry, "apparatus");
                row.put("ageIssue", ageIssue(p, entry, competition));
                players.add(row);
            }
        }
        Map<String, Object> discount = new LinkedHashMap<>();
        discount.put("enabled", discountEnabled);
        discount.put("percentOff", 100); // payment.config.js DISCOUNT_PERCENT
        out.put("discount", discount);
        Map<String, Object> shown = new LinkedHashMap<>();
        for (String k : List.of("_id", "name", "coach", "description", "isActive")) {
            putDefined(shown, team, k);
        }
        shown.put("maxTeamSize", competition.get("maxTeamSize"));
        shown.put("players", players);
        for (String k : List.of("isSubmitted", "paymentStatus", "paymentAmount", "submittedAt")) {
            putDefined(shown, registered, k);
        }
        List<Object> paid = new ArrayList<>();
        if (registered.get("paidEntries") instanceof List<?> l) {
            for (Object e : l) {
                Object p = JsValues.get(e, "player");
                Object id = JsValues.get(p, "_id");
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("player", JsValues.string(id != null ? id : p));
                putDefined(row, (Map<?, ?>) e, "amount");
                putDefined(row, (Map<?, ?>) e, "paidAt");
                paid.add(row);
            }
        }
        shown.put("paidEntries", paid);
        Map<String, Object> fees = new LinkedHashMap<>();
        for (String k : List.of(
                "_id",
                "name",
                "playerFee",
                "apparatusFees",
                "endDate",
                "registrationOpenDate",
                "feeDueDate",
                "lateFee")) {
            putDefined(fees, competition, k);
        }
        shown.put("competition", fees);
        out.put("team", shown);
        out.put("totalTeams", teams.size());
        return out;
    }

    private static double number(@Nullable Object v) {
        return v == null ? Double.NaN : com.mallakhamb.kernel.number.JsNumber.numberOf(JsValues.string(v));
    }

    private static double or(double v, double fallback) {
        return Double.isNaN(v) || v == 0 ? fallback : v;
    }
}
