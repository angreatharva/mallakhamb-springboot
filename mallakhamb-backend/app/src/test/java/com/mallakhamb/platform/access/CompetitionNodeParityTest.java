package com.mallakhamb.platform.access;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.web.ErrorBody;
import com.mallakhamb.platform.web.body.V8Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Competition scope, competition access and the lock against {@code contract/competition.json} (Node's
 * middleware with stub repositories and a pinned clock): the same refusal, or the same {@code req.competitionId}.
 */
class CompetitionNodeParityTest {

    private static JsonNode vectors() throws Exception {
        return JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "competition.json")));
    }

    private static @Nullable Object js(@Nullable JsonNode n) {
        return n == null || n.isMissingNode() ? null : V8Json.parse(n.toString());
    }

    /** A vector's {@code req}. */
    @SuppressWarnings("unchecked")
    private static RouteContext context(JsonNode in) {
        Map<String, Object> user = (Map<String, Object>) js(in.get("user"));
        Map<String, Object> headers = in.has("headers") ? (Map<String, Object>) js(in.get("headers")) : Map.of();
        Map<String, Object> query = in.has("query") ? (Map<String, Object>) js(in.get("query")) : Map.of();
        Map<String, String> params = new HashMap<>();
        if (in.has("params")) {
            in.get("params")
                    .properties()
                    .forEach(e -> params.put(e.getKey(), e.getValue().asString()));
        }
        Object assignments = js(in.get("judgeAssignments"));
        Object[] competitionId = {js(in.get("competitionId"))};
        return new RouteContext() {
            @Override
            public @Nullable Map<String, Object> user() {
                return user;
            }

            @Override
            public @Nullable String userType() {
                return in.has("userType") ? in.get("userType").asString() : null;
            }

            @Override
            public @Nullable String header(String name) {
                return (String) headers.get(name);
            }

            @Override
            public @Nullable Object body() {
                return js(in.get("body"));
            }

            @Override
            public Map<String, Object> query() {
                return query;
            }

            @Override
            public Map<String, String> params() {
                return params;
            }

            @Override
            public List<Map<String, Object>> judgeAssignments() {
                return assignments instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
            }

            @Override
            public String method() {
                return in.has("method") ? in.get("method").asString() : "POST";
            }

            @Override
            public @Nullable Object competitionId() {
                return competitionId[0];
            }

            @Override
            public void competitionId(@Nullable Object id) {
                competitionId[0] = id;
            }
        };
    }

    private static void assertOutcome(
            String what, JsonNode outcome, AccessMatrix.@Nullable Refusal refusal, RouteContext ctx) {
        if (outcome.has("next")) {
            assertThat(refusal).as(what + " goes on").isNull();
            assertThat(JsJson.stringify(ctx.competitionId()))
                    .as(what + " req.competitionId")
                    .isEqualTo(outcome.get("competitionId").toString());
        } else {
            assertThat(refusal).as(what + " is refused").isNotNull();
            assertThat(refusal.status())
                    .as(what)
                    .isEqualTo(outcome.get("status").asInt());
            assertThat(JsJson.stringify(refusal.body()))
                    .as(what)
                    .isEqualTo(outcome.get("body").asString());
        }
    }

    @Test
    void competitionContextIsNodes() throws Exception {
        for (JsonNode v : vectors().get("context")) {
            RouteContext ctx = context(v.get("input"));
            assertOutcome(v.get("name").asString(), v.get("outcome"), CompetitionScope.validateContext(ctx), ctx);
        }
    }

    @Test
    void competitionAccessIsNodes() throws Exception {
        for (JsonNode v : vectors().get("access")) {
            RouteContext ctx = context(v.get("input"));
            JsonNode o = v.get("options");
            AccessMatrix.Refusal r = CompetitionScope.requireAccess(
                    ctx,
                    o.has("param") ? o.get("param").asString() : null,
                    o.has("query") ? o.get("query").asString() : null);
            assertOutcome(v.get("name").asString(), v.get("outcome"), r, ctx);
        }
    }

    @Test
    void theLockIsNodes() throws Exception {
        JsonNode root = vectors();
        Map<String, Map<String, Object>> docs = new HashMap<>();
        root.get("competitions").properties().forEach(e -> {
            Map<String, Object> doc = new LinkedHashMap<>();
            e.getValue().properties().forEach(f -> {
                JsonNode n = f.getValue();
                // Mongo hands back a Date for a Date field; the oracle wrote it as an ISO string
                doc.put(
                        f.getKey(),
                        f.getKey().equals("endDate") && n.asString().length() > 10
                                ? Date.from(Instant.parse(n.asString()))
                                : n.asString());
            });
            docs.put(e.getKey(), doc);
        });
        CompetitionLock.Competitions competitions = id -> {
            Object value = id instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : id;
            if (value instanceof Number) {
                return null; // Mongoose casts a number to an ObjectId that matches nothing here
            }
            if (!(value instanceof String s) || !s.matches("[0-9a-fA-F]{24}")) {
                throw new CompetitionLock.CastError(value);
            }
            return docs.get(s);
        };
        CompetitionLock lock = new CompetitionLock(
                competitions, Clock.fixed(Instant.ofEpochMilli(root.get("now").asLong()), ZoneOffset.UTC));
        for (JsonNode v : root.get("lock")) {
            RouteContext ctx = context(v.get("input"));
            JsonNode o = v.get("options");
            AccessMatrix.Refusal r;
            try {
                r = lock.check(ctx, o.has("param") ? o.get("param").asString() : null);
            } catch (CompetitionLock.CastError e) {
                ErrorBody.Failure f = ErrorBody.of("INVALID_INPUT", 400, e.nodeMessage(), Map.of(), "unknown")
                        .error();
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("message", f.message());
                error.put("code", f.code());
                error.put("correlationId", f.correlationId());
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("success", false);
                body.put("error", error);
                r = new AccessMatrix.Refusal(400, body);
            }
            assertOutcome(v.get("name").asString(), v.get("outcome"), r, ctx);
        }
        assertThat(new ArrayList<>(docs.keySet())).hasSize(7);
    }
}
