package com.mallakhamb.modules.registration.application;

import com.mallakhamb.engines.eligibility.Eligibility;
import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.kernel.vocabulary.CompetitionStatus;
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
    private void assertAgeGroup(Map<String, ?> player, Object gender, Object ageGroup, Map<String, ?> competition) {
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

    private static double number(@Nullable Object v) {
        return v == null ? Double.NaN : com.mallakhamb.kernel.number.JsNumber.numberOf(JsValues.string(v));
    }

    private static double or(double v, double fallback) {
        return Double.isNaN(v) || v == 0 ? fallback : v;
    }
}
