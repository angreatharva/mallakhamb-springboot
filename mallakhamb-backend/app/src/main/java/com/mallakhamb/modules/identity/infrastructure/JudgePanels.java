package com.mallakhamb.modules.identity.infrastructure;

import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mongodb.client.MongoDatabase;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * What a judge's login reads besides the account: their panel seats (Judge, judgeassignments) and the competitions
 * they sit in, as judge-assignment.util.js and BaseRepository.find read them (lean, no sort: the server's order).
 * Identity reads these directly, as judge.service.js does, until the judging and competition modules exist.
 */
@Component
public class JudgePanels {

    /** judge.service.js loginJudge's competition select. */
    static final String COMPETITION_CARD =
            "_id name level place startDate endDate status apparatusConfig apparatusByGender ageGroups customAgeGroups";

    private final MongoDatabase db;
    private final MongooseCompat compat;

    public JudgePanels(MongoTemplate mongo, MongooseCompat compat) {
        this.db = mongo.getDb();
        this.compat = compat;
    }

    /** {@code loadAssignments(judgeRepository, judgeAccountId)}: the account's active seats. */
    public List<Document> assignments(Object judgeAccountId) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("judgeAccount", judgeAccountId);
        query.put("isActive", Map.of("$ne", false));
        return compat.find(db, "Judge", compat.notDeleted("Judge", query), null);
    }

    /** {@code competitionRepository.find({ _id: { $in: ids } }, { select })}, soft-deleted ones left out. */
    public List<Document> competitions(List<String> ids) {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("_id", Map.of("$in", ids));
        return compat.find(db, "Competition", compat.notDeleted("Competition", query), COMPETITION_CARD);
    }
}
