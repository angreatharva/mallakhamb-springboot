package com.mallakhamb.modules.competition.application;

import com.mallakhamb.modules.registration.api.CoachInvites;
import com.mallakhamb.platform.access.CompetitionScope;
import com.mallakhamb.platform.cache.NodeCache;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.Principal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * The meets each role is offered: authentication.service.js getAssignedCompetitions, coach.service.js
 * getOpenCompetitions, competition.service.js getOpenCompetitions (cached), and the coach's team lookups.
 */
@Service
public class CompetitionMenuService {

    private static final String MODEL = "Competition";
    private static final int TTL = 300;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final NodeCache cache;

    public CompetitionMenuService(MongoTemplate mongo, MongooseCompat compat, NodeCache cache) {
        this.mongo = mongo;
        this.compat = compat;
        this.cache = cache;
    }

    /** competitionRepository.find(criteria): the soft-delete filter, no sort. */
    private List<Document> find(Map<String, Object> criteria) {
        return compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, criteria), null);
    }

    private List<Document> byIds(List<?> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", Map.of("$in", ids));
        return find(q);
    }

    /**
     * getAssignedCompetitions(userId, userType): the super admin every meet, an admin hers, a judge the meets of their
     * seats, a coach those where they hold an active entry, a player their team's at each level (their old team's at
     * the levels they set no team for).
     */
    public List<Document> assigned(Principal principal) {
        Map<String, Object> user = principal.user();
        String type = principal.userType().toLowerCase(java.util.Locale.ROOT);
        Object userId = principal.id();
        switch (type) {
            case "admin", "superadmin", "super_admin" -> {
                Object role = user.get("role");
                if ("superadmin".equals(role) || "super_admin".equals(role)) {
                    return find(new LinkedHashMap<>());
                }
                List<String> ids = new ArrayList<>();
                for (Object id : user.get("competitions") instanceof List<?> l ? l : List.of()) {
                    ids.add(JsValues.string(id));
                }
                return byIds(ids);
            }
            case "judge" -> {
                Map<String, Object> seats = new LinkedHashMap<>();
                seats.put("judgeAccount", userId);
                seats.put("isActive", Map.of("$ne", false));
                List<Map<String, Object>> assignments =
                        new ArrayList<>(compat.find(mongo.getDb(), "Judge", compat.notDeleted("Judge", seats), null));
                return byIds(new ArrayList<>(CompetitionScope.competitionsFor(assignments)));
            }
            case "coach" -> {
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("registeredTeams.coach", userId);
                q.put("registeredTeams.isActive", true);
                return find(q);
            }
            case "player" -> {
                List<?> locks = user.get("levelTeams") instanceof List<?> l ? l : List.of();
                Object team = user.get("team");
                if (!JsValues.truthy(team) && locks.isEmpty()) {
                    return List.of();
                }
                List<Object> or = new ArrayList<>();
                List<Object> lockedLevels = new ArrayList<>();
                for (Object entry : locks) {
                    lockedLevels.add(JsValues.get(entry, "level"));
                    or.add(new Document("level", JsValues.get(entry, "level"))
                            .append(
                                    "registeredTeams",
                                    new Document(
                                            "$elemMatch",
                                            new Document("team", JsValues.get(entry, "team"))
                                                    .append("isActive", true))));
                }
                if (JsValues.truthy(team)) {
                    or.add(new Document("level", new Document("$nin", lockedLevels))
                            .append(
                                    "registeredTeams",
                                    new Document("$elemMatch", new Document("team", team).append("isActive", true))));
                }
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("$or", or);
                return find(q);
            }
            default -> {
                return List.of();
            }
        }
    }

    /** coach.service.js getCoachTeams(coachId): active teams, newest first. */
    public List<Document> coachTeams(Object coachId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("coach", coachId);
        q.put("isActive", true);
        return compat.find(mongo.getDb(), "Team", q, null, new Document("createdAt", -1));
    }

    /** coach.service.js getOpenCompetitions(): upcoming, soonest first (not cached, no admins). */
    public List<Document> coachOpen(@Nullable Object coachId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("status", "upcoming");
        q.put("isDeleted", false);
        List<Document> open =
                compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, q), null, new Document("startDate", 1));
        // State / National / International: only invited or already-entered coaches see the meet
        return JsValues.truthy(coachId)
                ? open.stream().filter(c -> CoachInvites.mayEnter(c, coachId)).toList()
                : open;
    }

    /** competition.service.js getOpenCompetitions(): upcoming and running, soonest first, admins' cards, cached. */
    @SuppressWarnings("unchecked")
    public List<Document> open() {
        if (cache.get("competitions:open") instanceof List<?> hit) {
            return (List<Document>) hit;
        }
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("isDeleted", false);
        q.put("status", Map.of("$in", List.of("upcoming", "ongoing")));
        List<Document> found =
                compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, q), null, new Document("startDate", 1));
        compat.populate(mongo.getDb(), MODEL, found, "admins", "name email");
        cache.set("competitions:open", found, TTL);
        return found;
    }
}
