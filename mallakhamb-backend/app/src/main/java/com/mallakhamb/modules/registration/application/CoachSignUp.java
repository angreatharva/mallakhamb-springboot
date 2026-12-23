package com.mallakhamb.modules.registration.application;

import com.mallakhamb.modules.identity.api.PlayerAccounts;
import com.mallakhamb.modules.notification.api.Notifications;
import com.mallakhamb.platform.audit.AuditLogs;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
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
 * coach-player.service.js registerPlayer: a player with no email registered onto the coach's newest team, the coach
 * their contact and their password the coach's default; a same-name-and-birthday player refused unless confirmed.
 */
@Service
public class CoachSignUp {

    private static final Logger log = LoggerFactory.getLogger(CoachSignUp.class);
    private static final String COACH_RELATION = "Coach";
    private static final long DAY = 24L * 60 * 60 * 1000;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final PlayerAccounts accounts;
    private final PlayerTeams playerTeams;
    private final AuditLogs audit;
    private final Notifications notifications;
    private final Clock clock;

    public CoachSignUp(
            MongoTemplate mongo,
            MongooseCompat compat,
            PlayerAccounts accounts,
            PlayerTeams playerTeams,
            AuditLogs audit,
            Notifications notifications,
            Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.playerTeams = playerTeams;
        this.audit = audit;
        this.notifications = notifications;
        this.clock = clock;
    }

    private static ApiException invalid(String message) {
        return ApiException.of(ErrorCode.VALIDATION_ERROR, message, Map.of());
    }

    private static String fullName(Map<String, ?> p) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(p.get(k))) {
                parts.add(JsValues.string(p.get(k)));
            }
        }
        return String.join(" ", parts);
    }

    /** {@code exactName(value)}: the whole name, case-insensitive, matched literally. */
    private static Document exactName(@Nullable Object value) {
        String escaped = JsValues.string(value).replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
        return new Document("$regex", "^" + escaped + "$").append("$options", "i");
    }

    /** One possible duplicate: Player ID, name, roster team's name, and the team holding them at the level. */
    private record Match(
            Map<String, Object> shown, @Nullable Map<String, Object> heldAtLevel) {}

    /** _findSamePerson: up to five players with this name born on this day (UTC). */
    private List<Match> samePerson(
            @Nullable Object firstName, @Nullable Object lastName, Object dateOfBirth, @Nullable Object level) {
        long born = ((Date) dateOfBirth).getTime(); // the validator made it a Date
        long day = Math.floorDiv(born, DAY) * DAY;
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("firstName", exactName(firstName));
        q.put("lastName", exactName(lastName));
        q.put("dateOfBirth", new Document("$gte", new Date(day)).append("$lt", new Date(day + DAY)));
        List<Document> found = compat.find(mongo.getDb(), "Player", compat.notDeleted("Player", q), null, null, 0, 5);
        Set<String> held = new LinkedHashSet<>();
        if (JsValues.truthy(level)) {
            for (Document p : found) {
                String at = PlayerTeams.teamAtLevel(p, level);
                if (at != null) {
                    held.add(at);
                }
            }
        }
        Map<String, Object> heldName = new LinkedHashMap<>();
        if (!held.isEmpty()) {
            Map<String, Object> tq = new LinkedHashMap<>();
            tq.put("_id", new Document("$in", held.stream().map(ObjectId::new).toList()));
            for (Document t : compat.find(mongo.getDb(), "Team", compat.notDeleted("Team", tq), "name")) {
                heldName.put(JsValues.string(t.get("_id")), t.get("name"));
            }
        }
        List<Match> out = new ArrayList<>();
        for (Document p : found) {
            Document team = JsValues.truthy(p.get("team"))
                    ? compat.findById(mongo.getDb(), "Team", Objects.requireNonNull(p.get("team")), "name")
                    : null;
            Map<String, Object> shown = new LinkedHashMap<>();
            if (p.containsKey("loginId")) {
                shown.put("loginId", p.get("loginId"));
            }
            shown.put("name", fullName(p));
            shown.put("team", team != null && JsValues.truthy(team.get("name")) ? team.get("name") : null);
            String at = JsValues.truthy(level) ? PlayerTeams.teamAtLevel(p, level) : null;
            Map<String, Object> heldAtLevel = null;
            if (at != null) {
                heldAtLevel = new LinkedHashMap<>();
                heldAtLevel.put("_id", at);
                heldAtLevel.put("name", heldName.getOrDefault(at, "another team"));
            }
            out.add(new Match(shown, heldAtLevel));
        }
        return out;
    }

    /** registerPlayer(coachId, input, { competitionId }): the new player and the team. */
    public Map<String, Object> register(Object coachId, Map<String, Object> input, @Nullable Object competitionId) {
        return register(
                coachId, input, competitionId, null, new PlayerTeams.Actor(coachId, "coach"), "register-player");
    }

    /**
     * registerPlayer(coachId, input, { competitionId, level, actor, via }): the desk names the level and itself as the
     * actor; a confirmed namesake is then not checked again (the desk ran its own check).
     */
    public Map<String, Object> register(
            Object coachId,
            Map<String, Object> input,
            @Nullable Object competitionId,
            @Nullable Object givenLevel,
            PlayerTeams.Actor actor,
            String via) {
        return register(coachId, input, competitionId, givenLevel, actor, via, true);
    }

    /** {@code register} with {@code notify: false} (an imported sheet): the coach is mailed once for all of them. */
    public Map<String, Object> register(
            Object coachId,
            Map<String, Object> input,
            @Nullable Object competitionId,
            @Nullable Object givenLevel,
            PlayerTeams.Actor actor,
            String via,
            boolean notify) {
        Object level = JsValues.truthy(givenLevel) ? givenLevel : null;
        if (level == null && competitionId != null && JsValues.truthy(competitionId)) {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("_id", competitionId);
            Document meet = compat.findOne(mongo.getDb(), "Competition", compat.notDeleted("Competition", q), "level");
            level = meet != null && JsValues.truthy(meet.get("level")) ? meet.get("level") : null;
        }
        Map<String, Object> tq = new LinkedHashMap<>();
        tq.put("coach", coachId);
        tq.put("isActive", true);
        List<Document> teams = compat.find(mongo.getDb(), "Team", tq, null, new Document("createdAt", -1), 0, 1);
        if (teams.isEmpty()) {
            throw invalid("Create your team before registering players");
        }
        Document team = teams.getFirst();
        Document coach = compat.findById(mongo.getDb(), "Coach", coachId, null);
        if (coach == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Coach not found", Map.of());
        }
        if (!JsValues.truthy(coach.get("phone"))) {
            throw invalid("Add your phone number to your profile first — it is the contact for players you register");
        }
        Map<String, Object> guardian = new LinkedHashMap<>();
        guardian.put("name", JsStrings.trim(fullName(coach)));
        guardian.put("relation", COACH_RELATION);
        guardian.put("phone", coach.get("phone"));
        String password = accounts.defaultPassword(coachId);
        if (password == null || password.isEmpty()) {
            throw invalid("Set your default player password on your profile first");
        }
        Object firstName = input.get("firstName");
        Object lastName = input.get("lastName");
        Object dateOfBirth = Objects.requireNonNull(input.get("dateOfBirth"));
        Object confirm = input.get("confirmDuplicate");
        boolean confirmed = Boolean.TRUE.equals(confirm) || "true".equals(confirm);
        if (!confirmed || ("coach".equals(actor.type()) && JsValues.truthy(level))) {
            List<Match> matches = samePerson(firstName, lastName, dateOfBirth, level);
            String teamId = JsValues.string(team.get("_id"));
            if (confirmed) {
                Match taken = matches.stream()
                        .filter(m -> m.heldAtLevel() != null
                                && !teamId.equals(
                                        JsValues.string(m.heldAtLevel().get("_id"))))
                        .findFirst()
                        .orElse(null);
                if (taken != null) {
                    Map<String, Object> held = Objects.requireNonNull(taken.heldAtLevel());
                    Map<String, Object> details = new LinkedHashMap<>();
                    details.put("reason", "TEAM_FINAL_AT_LEVEL");
                    details.put("level", level);
                    details.put("team", held);
                    throw ApiException.of(
                            ErrorCode.CONFLICT,
                            JsValues.string(taken.shown().get("name")) + " is registered with "
                                    + JsValues.string(held.get("name")) + " for " + PlayerTeams.levelLabel(level)
                                    + ". A player's team is final for each level — if this is a different child, ask"
                                    + " the competition admin to register them.",
                            details);
                }
            } else if (!matches.isEmpty()) {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("reason", "POSSIBLE_DUPLICATE");
                details.put("matches", matches.stream().map(Match::shown).toList());
                throw ApiException.of(
                        ErrorCode.CONFLICT, "A player with this name and date of birth is already registered", details);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("firstName", firstName);
        data.put("lastName", lastName);
        data.put("dateOfBirth", dateOfBirth);
        data.put("gender", input.get("gender"));
        data.put("emailType", "none");
        data.put("guardian", guardian);
        data.put("registeredByCoach", coachId);
        Object consent = input.get("guardianConsent");
        if (Boolean.TRUE.equals(consent) || "true".equals(consent)) {
            data.put("consentAt", new Date(clock.millis()));
        }
        data.put("team", team.get("_id"));
        data.put("password", password);
        Document player = accounts.create(data);
        if (JsValues.truthy(level)) {
            playerTeams.setTeamAtLevel(
                    player, Objects.requireNonNull(team.get("_id")), Objects.requireNonNull(level), actor, via);
        }
        try {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("loginId", player.get("loginId"));
            details.put("team", JsValues.string(team.get("_id")));
            audit.logAction(new AuditLogs.Entry(
                    coachId,
                    "coach",
                    "COACH_REGISTERED_PLAYER",
                    "player",
                    JsValues.string(player.get("_id")),
                    details));
        } catch (RuntimeException e) {
            log.atError()
                    .addKeyValue("error", e.getMessage())
                    .log("Could not write the audit log for a coach player action");
        }
        if (notify) {
            notifications.coachPlayerId(coach, player, true, JsValues.string(team.get("name")));
        }
        Map<String, Object> shown = new LinkedHashMap<>();
        for (String k : List.of("_id", "firstName", "lastName", "loginId", "gender", "dateOfBirth", "emailType")) {
            if (player.containsKey(k)) {
                shown.put(k, player.get(k));
            }
        }
        shown.put("team", team.get("_id"));
        Map<String, Object> teamShown = new LinkedHashMap<>();
        teamShown.put("_id", team.get("_id"));
        teamShown.put("name", team.get("name"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("player", shown);
        out.put("team", teamShown);
        return out;
    }
}
