package com.mallakhamb.modules.identity.infrastructure;

import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.mongo.MongooseCompat;
import com.mallakhamb.platform.security.auth.SessionExtension;
import com.mongodb.client.MongoDatabase;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * What Node's authenticate middleware (auth.middleware.js) adds after it finds the account: a coach's team seat and a
 * judge's assignments. Held to {@code contract/account.json} (a co-coach's status, a judge's routes; K72).
 */
@Configuration(proxyBeanMethods = false)
public class SessionExtensions {

    /** Request attribute: {@code req.teamCoachId}, the main coach a co-coach works as. */
    public static final String TEAM_COACH_ID = "mallakhamb.teamCoachId";

    /** Request attribute: {@code req.coCoachOf}, the team a co-coach coaches. */
    public static final String CO_COACH_OF = "mallakhamb.coCoachOf";

    private static final Logger log = LoggerFactory.getLogger(SessionExtensions.class);

    /** team-coach.util.js {@code teamCoachOf(req)}: the coach a coach request acts as. */
    public static Object teamCoachOf(HttpServletRequest request, String userType, Object userId) {
        Object seat = request.getAttribute(TEAM_COACH_ID);
        return userType.equals("coach") && seat != null ? seat : userId;
    }

    /**
     * {@code resolveTeamCoach(user._id)}: a coach with an active team of their own works as themself; else the main
     * coach of the most recently updated active team listing them as a co-coach; else themself. A failure is logged
     * and the request goes on without a seat.
     */
    @Bean
    SessionExtension coachTeamSeat(MongoTemplate mongo, MongooseCompat compat) {
        return new SessionExtension() {
            @Override
            public String userType() {
                return "coach";
            }

            @Override
            public List<Map<String, Object>> extend(
                    HttpServletRequest request, Map<String, Object> user, Map<?, ?> claims) {
                try {
                    String id = JsValues.string(user.get("_id"));
                    String teamCoachId = id;
                    String coCoachOf = null;
                    if (ObjectId.isValid(id) && id.length() == 24) {
                        MongoDatabase db = mongo.getDb();
                        Map<String, Object> own = new LinkedHashMap<>();
                        own.put("coach", id);
                        own.put("isActive", Map.of("$ne", false));
                        if (compat.findOne(db, "Team", own, null) == null) {
                            Map<String, Object> coached = new LinkedHashMap<>();
                            coached.put("coCoaches", id);
                            coached.put("isActive", Map.of("$ne", false));
                            List<Document> teams =
                                    compat.find(db, "Team", coached, "coach", new Document("updatedAt", -1));
                            if (!teams.isEmpty() && teams.get(0).get("coach") != null) {
                                teamCoachId = JsValues.string(teams.get(0).get("coach"));
                                coCoachOf = JsValues.string(teams.get(0).get("_id"));
                            }
                        }
                    }
                    request.setAttribute(TEAM_COACH_ID, teamCoachId);
                    if (coCoachOf != null) {
                        request.setAttribute(CO_COACH_OF, coCoachOf);
                    }
                } catch (RuntimeException e) {
                    log.warn("Could not resolve the team this coach works for: {}", e.getMessage());
                }
                return List.of();
            }
        };
    }

    /**
     * {@code loadAssignments(judgeRepository, user._id, decoded.competitionId || null)}: the account's active seats,
     * in the token's competition when it has one. An empty list is "no access", never "unrestricted".
     */
    @Bean
    SessionExtension judgeAssignments(MongoTemplate mongo, MongooseCompat compat) {
        return new SessionExtension() {
            @Override
            public String userType() {
                return "judge";
            }

            @Override
            public List<Map<String, Object>> extend(
                    HttpServletRequest request, Map<String, Object> user, Map<?, ?> claims) {
                Object id = user.get("_id");
                if (!JsValues.truthy(id)) {
                    return List.of();
                }
                Map<String, Object> query = new LinkedHashMap<>();
                query.put("judgeAccount", id);
                query.put("isActive", Map.of("$ne", false));
                Object competitionId = claims.get("competitionId");
                if (JsValues.truthy(competitionId)) {
                    query.put("competition", competitionId);
                }
                List<Map<String, Object>> out = new java.util.ArrayList<>();
                compat.find(mongo.getDb(), "Judge", query, null).forEach(out::add);
                return out;
            }
        };
    }
}
