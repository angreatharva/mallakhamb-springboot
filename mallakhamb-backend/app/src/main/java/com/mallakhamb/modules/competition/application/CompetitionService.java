package com.mallakhamb.modules.competition.application;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.platform.cache.NodeCache;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * competition.service.js (CompetitionService) and competition.repository.js: the reads. Lists are cached for five
 * minutes under {@code competitions:*} and one competition under {@code competition:<id>}, as Node caches them.
 */
@Service
public class CompetitionService {

    private static final String MODEL = "Competition";
    private static final int TTL = 300;

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final NodeCache cache;
    private final Clock clock;

    public CompetitionService(MongoTemplate mongo, MongooseCompat compat, NodeCache cache, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.cache = cache;
        this.clock = clock;
    }

    /** {@code new NotFoundError('Competition', id)}. */
    static ApiException notFound(Object id) {
        return ApiException.of(
                ErrorCode.NOT_FOUND, "Competition with id '" + JsValues.string(id) + "' not found", Map.of());
    }

    /** A JS number as a Mongo count: NaN (and 0) mean "not applied". */
    private static int count(double n) {
        return Double.isNaN(n) ? 0 : (int) n;
    }

    /**
     * getCompetitions(filters, { page, limit, sort }): {@code { competitions, total, page, pages }}. {@code page} and
     * {@code limit} are JS numbers (NaN included: no skip, no limit, and null in the answer); {@code sort} is one field.
     */
    public Map<String, Object> list(
            @Nullable Object status,
            @Nullable Object level,
            double year,
            @Nullable Object search,
            double page,
            double limit,
            Document sort) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("isDeleted", false);
        if (JsValues.truthy(status)) {
            criteria.put("status", status);
        }
        if (JsValues.truthy(level)) {
            criteria.put("level", level);
        }
        if (!Double.isNaN(year) && year != 0) {
            criteria.put("year", year);
        }
        if (JsValues.truthy(search)) {
            String s = JsValues.string(search);
            // String(search).slice(0, 100), every regex character escaped: a literal match
            String term = s.substring(0, Math.min(100, s.length())).replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
            criteria.put(
                    "$or",
                    List.of(
                            new Document("name", new Document("$regex", term).append("$options", "i")),
                            new Document("place", new Document("$regex", term).append("$options", "i"))));
        }
        Map<String, Object> keyed = new LinkedHashMap<>();
        keyed.put("criteria", criteria);
        keyed.put("page", page);
        keyed.put("limit", limit);
        keyed.put("sort", sort);
        String key = "competitions:list:" + JsJson.stringify(keyed);
        Object cached = cache.get(key);
        if (cached != null) {
            @SuppressWarnings("unchecked")
            Map<String, Object> hit = (Map<String, Object>) cached;
            return hit;
        }
        Map<String, Object> query = compat.notDeleted(MODEL, criteria);
        List<Document> competitions =
                compat.find(mongo.getDb(), MODEL, query, null, sort, count((page - 1) * limit), count(limit));
        compat.populate(mongo.getDb(), MODEL, competitions, "admins", "name email");
        long total = compat.count(mongo.getDb(), MODEL, query);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("competitions", competitions);
        result.put("total", total);
        result.put("page", page);
        result.put("pages", Math.ceil(total / limit));
        cache.set(key, result, TTL);
        return result;
    }

    /** getUpcomingCompetitions({ limit }): starting after now, soonest first. */
    public List<Document> upcoming(double limit) {
        String key = "competitions:upcoming:" + JsNumber.toString(limit);
        Object cached = cache.get(key);
        if (cached != null) {
            @SuppressWarnings("unchecked")
            List<Document> hit = (List<Document>) cached;
            return hit;
        }
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("startDate", Map.of("$gt", new Date(clock.millis())));
        criteria.put("isDeleted", false);
        List<Document> competitions = compat.find(
                mongo.getDb(),
                MODEL,
                compat.notDeleted(MODEL, criteria),
                null,
                new Document("startDate", 1),
                0,
                count(limit));
        compat.populate(mongo.getDb(), MODEL, competitions, "admins", "name email");
        cache.set(key, competitions, TTL);
        return competitions;
    }

    /** getCompetitionsByStatus(status, { page, limit }): the repository reads the limit only. */
    public List<Document> byStatus(String status, double limit) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        criteria.put("status", status);
        criteria.put("isDeleted", false);
        return compat.find(mongo.getDb(), MODEL, compat.notDeleted(MODEL, criteria), null, null, 0, count(limit));
    }

    /** getCompetitionById(id, { includeRegisteredTeams }): the entries only when asked for. */
    public Document get(String id, boolean includeRegisteredTeams) {
        String key = "competition:" + id + (includeRegisteredTeams ? ":full" : "");
        if (cache.get(key) instanceof Document hit) {
            return hit;
        }
        Map<String, Object> byId = new LinkedHashMap<>();
        byId.put("_id", id);
        Document competition = compat.findOne(
                mongo.getDb(),
                MODEL,
                compat.notDeleted(MODEL, byId),
                includeRegisteredTeams ? null : "-registeredTeams");
        if (competition == null || JsValues.truthy(competition.get("isDeleted"))) {
            throw notFound(id);
        }
        List<Document> one = new ArrayList<>(List.of(competition));
        compat.populate(mongo.getDb(), MODEL, one, "admins", "name email");
        if (includeRegisteredTeams) {
            compat.populate(mongo.getDb(), MODEL, one, "registeredTeams.team", "name");
            compat.populate(mongo.getDb(), MODEL, one, "registeredTeams.coach", "name email");
        }
        cache.set(key, competition, TTL);
        return competition;
    }
}
