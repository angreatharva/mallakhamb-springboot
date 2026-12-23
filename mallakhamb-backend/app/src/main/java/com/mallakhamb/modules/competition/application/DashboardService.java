package com.mallakhamb.modules.competition.application;

import com.mallakhamb.engines.fees.Fees;
import com.mallakhamb.platform.cache.NodeCache;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.text.LocaleCompare;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * admin.service.js getDashboardStats and getSystemHealth; super-admin.service.js getSystemStats and
 * getSuperAdminDashboard: counts read off a meet's entries (and, for the Super Admin, the players behind them).
 */
@Service
public class DashboardService {

    private static final String MODEL = "Competition";

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final NodeCache cache;
    private final com.mallakhamb.modules.notification.api.Notifications notifications;

    public DashboardService(
            MongoTemplate mongo,
            MongooseCompat compat,
            NodeCache cache,
            com.mallakhamb.modules.notification.api.Notifications notifications) {
        this.mongo = mongo;
        this.compat = compat;
        this.cache = cache;
        this.notifications = notifications;
    }

    private static List<?> list(@Nullable Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static boolean male(@Nullable Object gender) {
        return "Male".equals(gender);
    }

    private static boolean female(@Nullable Object gender) {
        return "Female".equals(gender);
    }

    /** competitionRepository.findById(id): the live meet, or NotFoundError('Competition'). */
    private Document competition(@Nullable Object competitionId) {
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", competitionId);
        Document found =
                competitionId == null ? null : compat.findOne(mongo.getDb(), MODEL, compat.notDeleted(MODEL, q), null);
        if (found == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Competition not found", Map.of());
        }
        return found;
    }

    /** getDashboardStats(competitionId): the meet's active entries (isActive !== false) and its active judges. */
    public Map<String, Object> adminStats(@Nullable Object competitionId) {
        Document competition = competition(competitionId);
        List<Object> active = new ArrayList<>();
        for (Object rt : list(competition.get("registeredTeams"))) {
            if (!Boolean.FALSE.equals(JsValues.get(rt, "isActive"))) {
                active.add(rt);
            }
        }
        int participants = 0;
        int boys = 0;
        int girls = 0;
        int boysTeams = 0;
        int girlsTeams = 0;
        int submitted = 0;
        for (Object rt : active) {
            List<?> players = list(JsValues.get(rt, "players"));
            participants += players.size();
            boolean hasBoys = false;
            boolean hasGirls = false;
            for (Object p : players) {
                Object g = JsValues.get(p, "gender");
                boys += male(g) ? 1 : 0;
                girls += female(g) ? 1 : 0;
                hasBoys |= male(g);
                hasGirls |= female(g);
            }
            boysTeams += hasBoys ? 1 : 0;
            girlsTeams += hasGirls ? 1 : 0;
            submitted += JsValues.truthy(JsValues.get(rt, "isSubmitted")) ? 1 : 0;
        }
        Map<String, Object> judges = new LinkedHashMap<>();
        judges.put("competition", competitionId);
        judges.put("isActive", true);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalTeams", active.size());
        out.put("totalParticipants", participants);
        out.put("boysTeams", boysTeams);
        out.put("girlsTeams", girlsTeams);
        out.put("totalBoys", boys);
        out.put("totalGirls", girls);
        out.put("submittedTeams", submitted);
        out.put("totalJudges", (int) compat.count(mongo.getDb(), "Judge", compat.notDeleted("Judge", judges)));
        out.put("ageGenderBreakdown", Fees.ageGenderBreakdown(active, LocaleCompare.comparator()));
        Map<String, Object> meet = new LinkedHashMap<>();
        for (String k : List.of("name", "startDate", "endDate", "status")) {
            if (competition.get(k) != null) {
                meet.put(k, competition.get(k));
            }
        }
        out.put("competition", meet);
        return out;
    }

    /**
     * getSystemHealth(): the database by a count, the cache by a read, the mail provider's own check (a fresh Gmail
     * token; 'none' always verifies), this process's uptime and heap in MB.
     */
    public Map<String, Object> health() {
        String database;
        try {
            compat.count(mongo.getDb(), "Admin", Map.of());
            database = "healthy";
        } catch (RuntimeException e) {
            database = "unhealthy";
        }
        cache.get("health_check");
        Runtime rt = Runtime.getRuntime();
        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("used", (rt.totalMemory() - rt.freeMemory()) / 1024 / 1024);
        memory.put("total", rt.totalMemory() / 1024 / 1024);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("database", database);
        out.put("cache", "healthy");
        out.put("email", notifications.status());
        out.put("uptime", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        out.put("memory", memory);
        return out;
    }

    /** getSystemStats(): admins, coaches, teams and live meets (the soft-delete filter where a model has it). */
    public Map<String, Object> systemStats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("admins", (int) compat.count(mongo.getDb(), "Admin", compat.notDeleted("Admin", Map.of())));
        out.put("coaches", (int) compat.count(mongo.getDb(), "Coach", compat.notDeleted("Coach", Map.of())));
        out.put("teams", (int) compat.count(mongo.getDb(), "Team", compat.notDeleted("Team", Map.of())));
        out.put("competitions", (int) compat.count(mongo.getDb(), MODEL, compat.notDeleted(MODEL, Map.of())));
        return out;
    }

    /** {@code playerRepository.find({ _id: { $in: ids } })}, by id. */
    private Map<String, Document> players(List<Object> ids) {
        Map<String, Document> byId = new HashMap<>();
        Map<String, Object> q = new LinkedHashMap<>();
        q.put("_id", Map.of("$in", ids));
        for (Document p : compat.find(mongo.getDb(), "Player", compat.notDeleted("Player", q), null)) {
            byId.put(JsValues.string(p.get("_id")), p);
        }
        return byId;
    }

    /** An entry's player's gender: the entry's own, else the player's. */
    private static @Nullable Object genderOf(Object entry, Map<String, Document> players) {
        Object own = JsValues.get(entry, "gender");
        if (JsValues.truthy(own)) {
            return own;
        }
        Document player = players.get(JsValues.string(JsValues.get(entry, "player")));
        return player == null ? null : player.get("gender");
    }

    private static List<Object> activeEntries(Document competition) {
        List<Object> out = new ArrayList<>();
        for (Object rt : list(competition.get("registeredTeams"))) {
            if (JsValues.truthy(JsValues.get(rt, "isActive"))) {
                out.add(rt);
            }
        }
        return out;
    }

    private static List<Object> playerIds(List<Object> entries) {
        List<Object> ids = new ArrayList<>();
        for (Object rt : entries) {
            for (Object p : list(JsValues.get(rt, "players"))) {
                if (JsValues.truthy(JsValues.get(p, "player"))) {
                    ids.add(JsValues.get(p, "player"));
                }
            }
        }
        return ids;
    }

    /**
     * getSuperAdminDashboard(competitionId): the system counts, and either one meet's entries (isActive truthy) or
     * every live meet's, a team or player counted once across meets.
     */
    public Map<String, Object> superDashboard(@Nullable Object competitionId) {
        Map<String, Object> stats = new LinkedHashMap<>();
        if (JsValues.truthy(competitionId)) {
            List<Object> entries = activeEntries(competition(competitionId));
            Map<String, Document> players = players(playerIds(entries));
            int boysTeams = 0;
            int girlsTeams = 0;
            int boys = 0;
            int girls = 0;
            for (Object rt : entries) {
                boolean hasBoys = false;
                boolean hasGirls = false;
                for (Object p : list(JsValues.get(rt, "players"))) {
                    Object g = genderOf(p, players);
                    hasBoys |= male(g);
                    hasGirls |= female(g);
                    boys += male(g) ? 1 : 0;
                    girls += female(g) ? 1 : 0;
                }
                boysTeams += hasBoys ? 1 : 0;
                girlsTeams += hasGirls ? 1 : 0;
            }
            stats.put("totalTeams", entries.size());
            stats.put("totalParticipants", boys + girls);
            stats.put("boysTeams", boysTeams);
            stats.put("girlsTeams", girlsTeams);
            stats.put("totalBoys", boys);
            stats.put("totalGirls", girls);
            stats.put("ageGenderBreakdown", Fees.ageGenderBreakdown(entries, LocaleCompare.comparator()));
        } else {
            Map<String, Object> live = new LinkedHashMap<>();
            live.put("isDeleted", false);
            List<Document> all = compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, live), null);
            Set<String> teams = new LinkedHashSet<>();
            Set<String> uniquePlayers = new LinkedHashSet<>();
            Map<String, boolean[]> teamGenders = new LinkedHashMap<>();
            int activeCompetitions = 0;
            for (Document competition : all) {
                activeCompetitions += JsValues.truthy(competition.get("isActive")) ? 1 : 0;
                List<Object> entries = activeEntries(competition);
                Map<String, Document> players = players(playerIds(entries));
                for (Object rt : entries) {
                    String team = JsValues.string(JsValues.get(rt, "team"));
                    teams.add(team);
                    boolean[] seen = teamGenders.computeIfAbsent(team, k -> new boolean[2]);
                    for (Object p : list(JsValues.get(rt, "players"))) {
                        uniquePlayers.add(JsValues.string(JsValues.get(p, "player")));
                        Object g = genderOf(p, players);
                        seen[0] |= male(g);
                        seen[1] |= female(g);
                    }
                }
            }
            int boysTeams = 0;
            int girlsTeams = 0;
            for (boolean[] seen : teamGenders.values()) {
                boysTeams += seen[0] ? 1 : 0;
                girlsTeams += seen[1] ? 1 : 0;
            }
            Map<String, Document> found = players(new ArrayList<>(uniquePlayers));
            int boys = 0;
            int girls = 0;
            for (Document p : found.values()) {
                boys += male(p.get("gender")) ? 1 : 0;
                girls += female(p.get("gender")) ? 1 : 0;
            }
            stats.put("totalTeams", teams.size());
            stats.put("totalParticipants", found.size());
            stats.put("boysTeams", boysTeams);
            stats.put("girlsTeams", girlsTeams);
            stats.put("totalBoys", boys);
            stats.put("totalGirls", girls);
            stats.put("totalCompetitions", all.size());
            stats.put("activeCompetitions", activeCompetitions);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("competitionId", JsValues.truthy(competitionId) ? competitionId : null);
        out.put("stats", systemStats());
        out.put("competitionStats", stats);
        return out;
    }
}
