package com.mallakhamb.platform.audit;

import com.mallakhamb.kernel.number.JsNumber;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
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
import org.springframework.stereotype.Component;

/**
 * correction.service.js {@code list} and {@code undo}: everything on record newest first (sign-ins left out), and a
 * field edit put back through the service that made it ({@link Corrections#registerUndo}), marked undone.
 */
@Component
public class History {

    private static final String MODEL = "AuditLog";
    private static final List<String> NOISE = List.of("LOGIN", "LOGOUT", "OTP_GENERATED", "OTP_VERIFIED");

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Corrections corrections;
    private final Clock clock;

    public History(MongoTemplate mongo, MongooseCompat compat, Corrections corrections, Clock clock) {
        this.mongo = mongo;
        this.compat = compat;
        this.corrections = corrections;
        this.clock = clock;
    }

    /** JS {@code Number(value)} on a query value (absent: NaN). */
    private static double number(@Nullable Object value) {
        return value == null ? Double.NaN : JsNumber.numberOf(JsValues.string(value));
    }

    /** {@code Number(v) || fallback}. */
    private static double or(double v, double fallback) {
        return Double.isNaN(v) || v == 0 ? fallback : v;
    }

    /** list({ entity, competitionId, entityId, q, correctionsOnly, page = 1, limit = 50 }). */
    public Map<String, Object> list(Map<String, Object> params) {
        Map<String, Object> query = new LinkedHashMap<>();
        if (JsValues.truthy(params.get("entity"))) {
            query.put("resource", params.get("entity"));
        }
        if (JsValues.truthy(params.get("entityId"))) {
            query.put("resourceId", JsValues.string(params.get("entityId")));
        }
        if (JsValues.truthy(params.get("competitionId"))) {
            query.put("details.competition", JsValues.string(params.get("competitionId")));
        }
        if ("true".equals(params.get("correctionsOnly"))) {
            query.put("details.correction", true);
        }
        query.put("action", Map.of("$nin", NOISE));
        if (JsValues.truthy(params.get("q"))) {
            String escaped = JsValues.string(params.get("q")).replaceAll("[.*+?^${}()|\\[\\]\\\\]", "\\\\$0");
            // escaped, then cut at 60, as Node does
            String term = escaped.substring(0, Math.min(60, escaped.length()));
            List<Object> or = new ArrayList<>();
            for (String path : List.of("details.label", "details.reason", "action", "resourceId")) {
                or.add(new Document(path, new Document("$regex", term).append("$options", "i")));
            }
            query.put("$or", or);
        }
        double size = Math.min(Math.max(or(number(params.get("limit")), 50), 1), 200);
        double current = Math.max(or(number(params.get("page")), 1), 1);
        List<Document> rows = compat.find(
                mongo.getDb(), MODEL, query, null, new Document("createdAt", -1), (int) ((current - 1) * size), (int)
                        size);
        long total = compat.count(mongo.getDb(), MODEL, query);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Document r : rows) {
            Map<?, ?> details = r.get("details") instanceof Map<?, ?> d ? d : Map.of();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_id", r.get("_id"));
            row.put("at", r.get("createdAt"));
            row.put("action", r.get("action"));
            row.put("entity", r.get("resource"));
            row.put("entityId", r.get("resourceId"));
            row.put("actorId", r.get("adminId"));
            row.put("actorType", r.get("adminType"));
            row.put("actorName", JsValues.or(details.get("actorName"), null));
            row.put("label", JsValues.or(details.get("label"), null));
            row.put("reason", JsValues.or(details.get("reason"), null));
            row.put("changes", JsValues.truthy(details.get("changes")) ? details.get("changes") : List.of());
            row.put("competition", JsValues.or(details.get("competition"), null));
            row.put(
                    "undoable",
                    JsValues.truthy(details.get("undo"))
                            && corrections.undoerFor(r.get("resource")) != null
                            && !JsValues.truthy(details.get("undoneAt")));
            row.put("undoneAt", JsValues.or(details.get("undoneAt"), null));
            if (!JsValues.truthy(details.get("correction"))) {
                row.put("details", r.get("details"));
            }
            out.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", current);
        result.put("pages", Math.max(Math.ceil(total / size), 1));
        result.put("rows", out);
        return result;
    }

    private static ApiException rule(String message) {
        return ApiException.of(ErrorCode.BUSINESS_RULE_VIOLATION, message, Map.of());
    }

    /** undo(actor, logId, reason): the old values back through the owner, as a new correction; this one marked undone. */
    @SuppressWarnings("unchecked")
    public void undo(Corrections.Actor actor, String logId, @Nullable Object reason) {
        String why = Corrections.requireReason(reason);
        Document row = compat.findById(mongo.getDb(), MODEL, logId, null);
        if (row == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "History entry not found", Map.of());
        }
        Map<?, ?> details = row.get("details") instanceof Map<?, ?> d ? d : Map.of();
        Object values = details.get("undo");
        Corrections.Undoer undoer = corrections.undoerFor(row.get("resource"));
        if (!JsValues.truthy(values) || !(values instanceof Map<?, ?>) || undoer == null) {
            throw rule("This change cannot be undone from History. Correct it the same way it was made.");
        }
        if (JsValues.truthy(details.get("undoneAt"))) {
            throw rule("This change was already undone.");
        }
        undoer.undo(
                actor,
                JsValues.string(row.get("resourceId")),
                new LinkedHashMap<>((Map<String, Object>) values),
                "Undo: " + why);
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("details.undoneAt", new Date(clock.millis()));
        set.put("details.undoneBy", JsValues.string(actor.id()));
        Map<String, Object> byId = new LinkedHashMap<>();
        byId.put("_id", row.get("_id"));
        compat.updateOne(mongo.getDb(), MODEL, byId, Map.of("$set", set), false);
    }
}
