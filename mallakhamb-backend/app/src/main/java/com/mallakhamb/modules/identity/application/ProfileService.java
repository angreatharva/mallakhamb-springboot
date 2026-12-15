package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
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
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * The role profiles: coach.service.js {@code getProfile} and {@code getCoachStatus}, player.service.js
 * {@code getPlayerProfile}, judge-account.service.js {@code getProfile}, {@code updateProfile},
 * {@code changePassword}. Held to {@code contract/account.json} (K72).
 */
@Service
public class ProfileService {

    private static final Logger log = LoggerFactory.getLogger(ProfileService.class);

    /** judge-account.service.js EDITABLE_PROFILE_FIELDS. */
    static final List<String> JUDGE_EDITABLE =
            List.of("firstName", "lastName", "phone", "stateUnit", "registrationNumber", "certificationLevel", "photo");

    /** judge-account.service.js ASSIGNMENT_FIELDS. */
    static final String ASSIGNMENT_FIELDS =
            "competition gender ageGroup competitionTypes apparatus judgeNo judgeType isActive";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final UserAccounts accounts;
    private final AccountService accountService;

    public ProfileService(
            MongoTemplate mongo, MongooseCompat compat, UserAccounts accounts, AccountService accountService) {
        this.mongo = mongo;
        this.compat = compat;
        this.accounts = accounts;
        this.accountService = accountService;
    }

    private static ApiException notFound(String resource) {
        return ApiException.of(ErrorCode.NOT_FOUND, resource + " not found", Map.of());
    }

    /** {@code coachService.getProfile(coachId)}: the coach, the team populated, the sensitive fields out. */
    public Map<String, Object> coachProfile(Object coachId) {
        Document coach = accounts.findById("coach", coachId, null);
        if (coach == null) {
            throw notFound("Coach");
        }
        compat.populate(mongo.getDb(), "Coach", coach, "team");
        return LoginService.stripSensitiveFields(coach);
    }

    /**
     * {@code playerService.getPlayerProfile(playerId)}: the player, the team populated; with no age group of their
     * own, the one of their first active entry in a competition.
     */
    public Map<String, Object> playerProfile(Object playerId) {
        Document player = accounts.findById("player", playerId, null);
        if (player == null) {
            throw notFound("Player");
        }
        compat.populate(mongo.getDb(), "Player", player, "team");
        Map<String, Object> profile = LoginService.stripSensitiveFields(player);
        if (!JsValues.truthy(profile.get("ageGroup"))) {
            try {
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("registeredTeams.players.player", playerId);
                q.put("registeredTeams.isActive", true);
                outer:
                for (Document c :
                        compat.find(mongo.getDb(), "Competition", compat.notDeleted("Competition", q), null)) {
                    for (Object rt : c.get("registeredTeams") instanceof List<?> l ? l : List.of()) {
                        if (!(rt instanceof Map<?, ?> team) || !JsValues.truthy(team.get("isActive"))) {
                            continue;
                        }
                        for (Object pe : team.get("players") instanceof List<?> l ? l : List.of()) {
                            if (pe instanceof Map<?, ?> entry
                                    && entry.get("player") != null
                                    && JsValues.string(entry.get("player")).equals(JsValues.string(playerId))
                                    && JsValues.truthy(entry.get("ageGroup"))) {
                                profile.put("ageGroup", entry.get("ageGroup"));
                                break outer;
                            }
                        }
                    }
                }
            } catch (RuntimeException e) {
                log.warn("Failed to populate age group from competitions: {}", e.getMessage());
            }
        }
        return profile;
    }

    /** {@code coachService.getCoachStatus(coachId)}: where the coach is in onboarding. */
    public Map<String, Object> coachStatus(Object coachId) {
        Map<String, Object> teamsQuery = new LinkedHashMap<>();
        teamsQuery.put("coach", coachId);
        teamsQuery.put("isActive", true);
        List<Document> teams = compat.find(
                mongo.getDb(), "Team", compat.notDeleted("Team", teamsQuery), null, new Document("createdAt", -1));
        Map<String, Object> out = new LinkedHashMap<>();
        if (teams.isEmpty()) {
            out.put("hasTeam", false);
            out.put("hasCompetition", false);
            out.put("step", "create-team");
            out.put("teamCount", 0);
            return out;
        }
        boolean hasCompetition = false;
        try {
            Map<String, Object> q = new LinkedHashMap<>();
            q.put("registeredTeams.coach", coachId);
            q.put("isDeleted", false); // BaseRepository.find replaces it with { $ne: true }
            hasCompetition = !compat.find(mongo.getDb(), "Competition", compat.notDeleted("Competition", q), null)
                    .isEmpty();
        } catch (RuntimeException e) {
            log.warn("Failed to check competition registration: {}", e.getMessage());
        }
        out.put("hasTeam", true);
        out.put("hasCompetition", hasCompetition);
        out.put("step", hasCompetition ? "dashboard" : "select-competition");
        out.put("teamCount", teams.size());
        return out;
    }

    /** {@code judgeAccountService.getProfile(accountId)}: the account, its name and its seats. */
    public Map<String, Object> judgeProfile(Object accountId) {
        Document account = accounts.findById("judge", accountId, null);
        if (account == null) {
            throw notFound("Judge account");
        }
        Map<String, Object> profile = LoginService.stripSensitiveFields(account);
        profile.put("name", JudgeLoginService.fullName(account));
        profile.put("assignments", assignments(accountId));
        return profile;
    }

    /** {@code getAssignments(accountId)}: the active seats newest first, each with its competition's card. */
    List<Map<String, Object>> assignments(Object accountId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("judgeAccount", accountId);
        q.put("isActive", Map.of("$ne", false));
        List<Document> seats = compat.find(
                mongo.getDb(),
                "Judge",
                compat.notDeleted("Judge", q),
                ASSIGNMENT_FIELDS,
                new Document("createdAt", -1));
        if (seats.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Document a : seats) {
            String id = a.containsKey("competition") ? JsValues.string(a.get("competition")) : "undefined";
            if (!id.isEmpty()) {
                ids.add(id);
            }
        }
        Map<String, Object> cq = new LinkedHashMap<>();
        cq.put("_id", Map.of("$in", new ArrayList<>(ids)));
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document c : compat.find(
                mongo.getDb(),
                "Competition",
                compat.notDeleted("Competition", cq),
                "_id name year place level status startDate endDate")) {
            byId.put(JsValues.string(c.get("_id")), c);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document a : seats) {
            Map<String, Object> seat = new LinkedHashMap<>(a);
            Document c = byId.get(JsValues.string(a.get("competition")));
            if (c != null) {
                seat.put("competition", c);
            }
            out.add(seat);
        }
        return out;
    }

    /** {@code judgeAccountService.updateProfile(accountId, updates)}: the editable fields, then the profile. */
    public Map<String, Object> judgeUpdateProfile(Object accountId, Map<String, Object> updates) {
        if (accounts.findById("judge", accountId, null) == null) {
            throw notFound("Judge account");
        }
        Map<String, Object> sanitized = RegistrationService.sanitizeUserData(updates);
        Map<String, Object> allowed = new LinkedHashMap<>();
        for (String field : JUDGE_EDITABLE) {
            if (sanitized.containsKey(field)) {
                allowed.put(field, sanitized.get(field));
            }
        }
        if (!allowed.isEmpty()) {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("_id", accountId);
            compat.findOneAndUpdate(mongo.getDb(), "JudgeAccount", filter, Map.of("$set", allowed));
            log.info("Judge profile updated (judgeAccountId={}, fields={})", accountId, allowed.keySet());
        }
        return judgeProfile(accountId);
    }

    /**
     * {@code judgeAccountService.changePassword(accountId, current, next)}: the current password checked (a non-string
     * one is bcrypt's error: 500), then the new one saved. No other session is ended here.
     */
    public void judgeChangePassword(Object accountId, @Nullable Object currentPassword, @Nullable Object newPassword) {
        Document account = accounts.findById("judge", accountId, "+password");
        if (account == null) {
            throw notFound("Judge account");
        }
        Object current = JsValues.truthy(currentPassword) ? currentPassword : "";
        Object stored = JsValues.truthy(account.get("password")) ? account.get("password") : "";
        if (!BcryptJs.compare(Objects.requireNonNull(current), stored)) {
            log.warn("Judge password change failed: wrong current password (judgeAccountId={})", accountId);
            throw LoginRefused.authentication("Current password is incorrect");
        }
        if (Objects.equals(currentPassword, newPassword)) {
            throw ApiException.of(
                    ErrorCode.VALIDATION_ERROR, "New password must be different from the current one", Map.of());
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("password", newPassword);
        accountService.savePassword("judge", accountId, changes);
        log.info("Judge password changed (judgeAccountId={})", accountId);
    }
}
