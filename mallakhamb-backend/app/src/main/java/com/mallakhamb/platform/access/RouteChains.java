package com.mallakhamb.platform.access;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each Node route's middleware, in the order Express runs it (route-security.json {@code chain}, gen-access replays
 * the router's dispatch): the platform steps Java runs before the handler (gen-access fails if one follows a module
 * step). Keyed by method and OpenAPI path ({@code /api/admin/teams/{teamId}/approve}).
 */
public final class RouteChains {

    /** One step: its kind and its options (a guard's name, a limiter's name, a lock's param, ...). */
    public record Step(String step, Map<String, String> options) {
        public @Nullable String option(String name) {
            return options.get(name);
        }
    }

    /** A route: its operation, capability, and platform steps in order. */
    public record Route(String operationId, Capability capability, List<Step> steps) {}

    private static final java.util.Set<String> PLATFORM = java.util.Set.of(
            "limiter", "featureGate", "authenticate", "guard", "competitionContext", "competitionAccess", "lock");

    private final Map<String, Route> routes;

    private RouteChains(Map<String, Route> routes) {
        this.routes = routes;
    }

    public static RouteChains load() {
        try (InputStream in = RouteChains.class.getResourceAsStream("/access/route-security.json")) {
            if (in == null) {
                throw new IllegalStateException("access/route-security.json missing (npm run gen:access)");
            }
            JsonNode root = JsonMapper.builder().build().readTree(in);
            Map<String, Route> routes = new HashMap<>();
            for (JsonNode op : root.get("operations")) {
                List<Step> steps = new ArrayList<>();
                for (JsonNode s : op.get("chain")) {
                    String kind = s.get("step").asString();
                    if (!PLATFORM.contains(kind)) {
                        break; // the module's own steps (validation, uploads) start here
                    }
                    Map<String, String> options = new HashMap<>();
                    s.properties().forEach(e -> {
                        if (!e.getKey().equals("step")) {
                            options.put(e.getKey(), e.getValue().asString());
                        }
                    });
                    steps.add(new Step(kind, Map.copyOf(options)));
                }
                routes.put(
                        key(op.get("method").asString(), op.get("path").asString()),
                        new Route(
                                op.get("operationId").asString(),
                                Capability.valueOf(op.get("capability").asString()),
                                List.copyOf(steps)));
            }
            return new RouteChains(Map.copyOf(routes));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The route for a method and a Spring pattern ({@code /api/v1/...} is Node's {@code /api/...}). */
    public @Nullable Route find(String method, String pattern) {
        String path = pattern.startsWith("/api/v1/") ? "/api/" + pattern.substring("/api/v1/".length()) : pattern;
        return routes.get(key(method, path));
    }

    public java.util.Collection<Route> all() {
        return routes.values();
    }

    private static String key(String method, String path) {
        return method + " " + path;
    }
}
