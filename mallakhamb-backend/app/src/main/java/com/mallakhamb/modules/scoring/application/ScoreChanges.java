package com.mallakhamb.modules.scoring.application;

import com.mallakhamb.engines.ranking.Ranking;
import com.mallakhamb.engines.runningorder.RunningOrder;
import com.mallakhamb.modules.certificates.application.CertificateIssuing;
import com.mallakhamb.modules.qualification.application.QualificationRecompute;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Service;

/**
 * scoring.service.js {@code _afterScoreChange(doc)}: after a score sheet changes, a Competition I change recomputes
 * the finals it feeds and a Competition II or III change marks its finals started (qualification.service.js
 * {@code markStarted}); first, it nudges the participation certificates. Never throws: the score write stands
 * regardless.
 */
@Service
public class ScoreChanges {

    private static final Logger log = LoggerFactory.getLogger(ScoreChanges.class);

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final Clock clock;
    private final QualificationRecompute qualification;
    private final CertificateIssuing certificates;

    public ScoreChanges(
            MongoTemplate mongo,
            MongooseCompat compat,
            Clock clock,
            QualificationRecompute qualification,
            CertificateIssuing certificates) {
        this.mongo = mongo;
        this.compat = compat;
        this.clock = clock;
        this.qualification = qualification;
        this.certificates = certificates;
    }

    /** {@code _afterScoreChange(doc)}, {@code doc} hydrated (a row's apparatus defaulted). */
    public void after(Map<String, Object> doc) {
        // Participation certificates: a published score may earn one. Debounced, never allowed to fail a score save.
        try {
            Object meet = JsValues.get(doc, "competition");
            Object meetId = JsValues.get(meet, "_id");
            certificates.nudge(JsValues.truthy(meetId) ? meetId : meet);
        } catch (RuntimeException e) {
            log.error("Certificate nudge failed");
        }
        try {
            String type = RunningOrder.toCompetitionTypeSlug(doc.get("competitionType"));
            Object competition = doc.get("competition");
            Object id = JsValues.get(competition, "_id");
            if (JsValues.truthy(id)) {
                competition = id; // doc.competition?._id || doc.competition
            }
            if ("competition_1".equals(type)) {
                qualification.onCompetitionOneChange(competition, doc.get("gender"), doc.get("ageGroup"));
                return;
            }
            Set<String> apparatus = new LinkedHashSet<>();
            if (doc.get("playerScores") instanceof List<?> rows) {
                for (Object row : rows) {
                    Object a = JsValues.get(row, "apparatus");
                    if (JsValues.truthy(a)) {
                        apparatus.add(Ranking.apparatusKey(a));
                    }
                }
            }
            markStarted(competition, type, doc.get("gender"), doc.get("ageGroup"), new ArrayList<>(apparatus));
        } catch (RuntimeException e) {
            log.error("Qualification hook failed");
        }
    }

    /** qualification.service.js {@code markStarted}: a final's list is frozen from its first score on. */
    void markStarted(
            @Nullable Object competition,
            String type,
            @Nullable Object gender,
            @Nullable Object ageGroup,
            List<String> apparatus) {
        if (!type.equals("competition_2") && !type.equals("competition_3")) {
            return;
        }
        try {
            Map<String, Object> filter = new LinkedHashMap<>();
            filter.put("competition", competition);
            filter.put("competitionType", type);
            filter.put("gender", gender);
            filter.put("ageGroup", ageGroup);
            filter.put("frozenAt", null);
            if (type.equals("competition_3") && !apparatus.isEmpty()) {
                filter.put("apparatus", Map.of("$in", apparatus));
            }
            Map<String, Object> set = new LinkedHashMap<>();
            set.put("frozenAt", Date.from(clock.instant())); // updateMany adds updatedAt (timestamps: true)
            compat.updateMany(mongo.getDb(), "Qualification", filter, Map.of("$set", set));
        } catch (RuntimeException e) {
            log.error("Could not mark a final started");
        }
    }
}
