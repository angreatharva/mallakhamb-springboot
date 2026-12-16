package com.mallakhamb.modules.payment.application;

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
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * admin.service.js {@code getTransactions}, {@code getTransactionDetails}, {@code getPaymentSummary} and
 * super-admin.service.js {@code getTransactions}. The Transaction schema has no {@code isDeleted} path, so
 * BaseRepository filters nothing out of these reads.
 */
@Service
public class TransactionReads {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;

    TransactionReads(MongoTemplate mongo, MongooseCompat compat) {
        this.mongo = mongo;
        this.compat = compat;
    }

    /** {@code getTransactions(filters, { page, limit })}: newest first, a page, each row with its own squad only. */
    public Map<String, Object> adminList(
            Object competitionId,
            @Nullable Object status,
            @Nullable Object startDate,
            @Nullable Object endDate,
            @Nullable Object teamId,
            @Nullable Object coachId,
            int page,
            int limit) {
        Map<String, Object> filters = new LinkedHashMap<>();
        filters.put("competition", competitionId);
        if (JsValues.truthy(status)) {
            filters.put("paymentStatus", status);
        }
        if (JsValues.truthy(teamId)) {
            filters.put("team", teamId);
        }
        if (JsValues.truthy(coachId)) {
            filters.put("coach", coachId);
        }
        if (JsValues.truthy(startDate) && JsValues.truthy(endDate)) {
            Map<String, Object> range = new LinkedHashMap<>();
            range.put("$gte", startDate);
            range.put("$lte", endDate);
            filters.put("createdAt", range);
        }
        List<Document> rows = compat.find(
                mongo.getDb(), "Transaction", filters, null, new Document("createdAt", -1), (page - 1) * limit, limit);
        long total = compat.count(mongo.getDb(), "Transaction", filters);
        compat.populate(mongo.getDb(), "Transaction", rows, "team");
        compat.populate(mongo.getDb(), "Transaction", rows, "coach");
        List<Object> out = new ArrayList<>();
        for (Map<String, Object> tx : attachSquads(rows)) {
            out.add(withCoachName(tx));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("transactions", out);
        result.put("total", total);
        result.put("page", page);
        result.put("pages", (long) Math.ceil((double) total / limit));
        return result;
    }

    /**
     * {@code attachTransactionSquads(transactions)}: the page's meets in one read, their entered athletes in another,
     * each row's {@code competition} narrowed to its own registration ({@code registeredTeams: [entry]}).
     */
    private List<Map<String, Object>> attachSquads(List<Document> transactions) {
        List<Map<String, Object>> out = new ArrayList<>(transactions);
        Set<Object> competitionIds = new LinkedHashSet<>();
        for (Document tx : transactions) {
            if (JsValues.truthy(tx.get("competition"))) {
                competitionIds.add(tx.get("competition"));
            }
        }
        if (competitionIds.isEmpty()) {
            return out;
        }
        Map<String, Object> byIds = new LinkedHashMap<>();
        byIds.put("_id", Map.of("$in", new ArrayList<>(competitionIds)));
        byIds.put("isDeleted", Map.of("$ne", true));
        Map<String, Document> competitionById = new LinkedHashMap<>();
        for (Document c : compat.find(mongo.getDb(), "Competition", byIds, "name year place registeredTeams")) {
            competitionById.put(String.valueOf(c.get("_id")), c);
        }
        Map<Object, Document[]> wanted = new LinkedHashMap<>();
        Set<Object> playerIds = new LinkedHashSet<>();
        for (Document tx : transactions) {
            Document competition = competitionById.get(String.valueOf(tx.get("competition")));
            Object team = tx.get("team") instanceof Document t ? t.get("_id") : tx.get("team");
            if (competition == null || !JsValues.truthy(team)) {
                continue;
            }
            for (Object rt : competition.getList("registeredTeams", Object.class, List.of())) {
                if (rt instanceof Document entry && String.valueOf(team).equals(String.valueOf(entry.get("team")))) {
                    wanted.put(tx.get("_id"), new Document[] {competition, entry});
                    for (Object p : entry.getList("players", Object.class, List.of())) {
                        if (p instanceof Document d && JsValues.truthy(d.get("player"))) {
                            playerIds.add(d.get("player"));
                        }
                    }
                    break;
                }
            }
        }
        Map<String, Document> playerById = new LinkedHashMap<>();
        if (!playerIds.isEmpty()) {
            Map<String, Object> q = Map.of("_id", Map.of("$in", new ArrayList<>(playerIds)));
            for (Document p : compat.find(mongo.getDb(), "Player", q, "firstName lastName gender")) {
                playerById.put(String.valueOf(p.get("_id")), p);
            }
        }
        for (int i = 0; i < out.size(); i++) {
            Document tx = transactions.get(i);
            Document[] match = wanted.get(tx.get("_id"));
            if (match == null) {
                continue;
            }
            Document competition = match[0];
            Map<String, Object> entry = new LinkedHashMap<>(match[1]);
            List<Object> players = new ArrayList<>();
            for (Object p : match[1].getList("players", Object.class, List.of())) {
                Map<String, Object> row = new LinkedHashMap<>((Document) p);
                Document player = playerById.get(String.valueOf(row.get("player")));
                if (player != null) {
                    Map<String, Object> card = new LinkedHashMap<>();
                    card.put("_id", player.get("_id"));
                    copy(card, player, "firstName");
                    copy(card, player, "lastName");
                    copy(card, player, "gender");
                    card.put("name", fullName(player));
                    row.put("player", card);
                }
                players.add(row);
            }
            entry.put("players", players);
            Map<String, Object> narrowed = new LinkedHashMap<>();
            narrowed.put("_id", competition.get("_id"));
            copy(narrowed, competition, "name");
            copy(narrowed, competition, "year");
            copy(narrowed, competition, "place");
            narrowed.put("registeredTeams", List.of(entry));
            Map<String, Object> row = new LinkedHashMap<>(tx);
            row.put("competition", narrowed);
            out.set(i, row);
        }
        return out;
    }

    /** {@code getTransactionDetails(id)}: the row by id (deleted or not), its team, coach and meet in full. */
    public Map<String, Object> details(Object transactionId) {
        Document tx = compat.findById(mongo.getDb(), "Transaction", transactionId, null);
        if (tx == null) {
            throw ApiException.of(ErrorCode.NOT_FOUND, "Transaction not found", Map.of());
        }
        for (String path : List.of("team", "coach", "competition")) {
            compat.populate(mongo.getDb(), "Transaction", tx, path);
        }
        return withCoachName(tx);
    }

    /** {@code getPaymentSummary(competitionId)}: every row of the meet, totals in rupees and counts by status. */
    public Map<String, Object> summary(Object competitionId) {
        List<Document> rows = compat.find(mongo.getDb(), "Transaction", Map.of("competition", competitionId), null);
        double total = 0;
        double paid = 0;
        int completed = 0;
        int pending = 0;
        int failed = 0;
        for (Document t : rows) {
            double amount = t.get("amount") instanceof Number n && JsValues.truthy(n) ? n.doubleValue() : 0;
            total += amount;
            Object status = t.get("paymentStatus");
            if ("completed".equals(status)) {
                paid += amount;
                completed++;
            } else if ("pending".equals(status)) {
                pending++;
            } else if ("failed".equals(status)) {
                failed++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalAmount", total);
        out.put("paidAmount", paid);
        out.put("pendingAmount", total - paid);
        out.put("transactionCount", rows.size());
        out.put("completedCount", completed);
        out.put("pendingCount", pending);
        out.put("failedCount", failed);
        return out;
    }

    /**
     * super-admin.service.js {@code getTransactions(competitionId)}: at most 200, newest first, the meet with its
     * entered athletes, the team and the coach.
     */
    public List<Document> superAdminList(@Nullable Object competitionId) {
        Map<String, Object> criteria = new LinkedHashMap<>();
        if (JsValues.truthy(competitionId)) {
            criteria.put("competition", competitionId);
        }
        List<Document> rows =
                compat.find(mongo.getDb(), "Transaction", criteria, null, new Document("createdAt", -1), 0, 200);
        compat.populate(mongo.getDb(), "Transaction", rows, "competition");
        List<Document> meets = new ArrayList<>();
        for (Document tx : rows) {
            // rows of one meet share its nested lists (populate copies shallowly): fill each meet once
            if (tx.get("competition") instanceof Document c
                    && meets.stream().noneMatch(m -> Objects.equals(m.get("_id"), c.get("_id")))) {
                meets.add(c);
            }
        }
        compat.populate(
                mongo.getDb(),
                "Competition",
                meets,
                "registeredTeams.players.player",
                "firstName lastName name gender");
        compat.populate(mongo.getDb(), "Transaction", rows, "team");
        compat.populate(mongo.getDb(), "Transaction", rows, "coach");
        return rows;
    }

    private static Map<String, Object> withCoachName(Map<String, Object> tx) {
        if (!(tx.get("coach") instanceof Map<?, ?> coach)) {
            return tx;
        }
        Map<String, Object> card = new LinkedHashMap<>();
        coach.forEach((k, v) -> card.put(String.valueOf(k), v));
        card.put("name", fullName(coach));
        Map<String, Object> out = new LinkedHashMap<>(tx);
        out.put("coach", card);
        return out;
    }

    /** user-projection.util.js {@code fullName(doc)}. */
    private static String fullName(Map<?, ?> doc) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(doc.get(k))) {
                parts.add(JsValues.string(doc.get(k)));
            }
        }
        return String.join(" ", parts).strip();
    }

    private static void copy(Map<String, Object> to, Map<String, Object> from, String key) {
        if (from.containsKey(key)) {
            to.put(key, from.get(key));
        }
    }
}
