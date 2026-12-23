package com.mallakhamb.platform.metrics;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The {@code uri} label (infrastructure/prometheus/route-label.js): the Express route pattern, never the concrete path,
 * from Node's own router (metrics/route-labels.json, gen/metrics-routes.js). Routes are tried in Node's order; a request
 * no route claims is {@code <deepest mount>/**}; one that never reached routing is {@code UNKNOWN}. At most 400 distinct
 * values, then {@code OTHER}.
 */
public final class RouteLabels {

    static final String UNKNOWN = "UNKNOWN";
    private static final int MAX_URIS = 400;
    private static final Pattern PARAM = Pattern.compile(":[A-Za-z0-9_]+");
    private static final Pattern V1 = Pattern.compile("^/api/v1(?=/|$)");
    private static final Pattern SENT_V1 = Pattern.compile("^/api/v1(?=/|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern API = Pattern.compile("^/api(/v1)?(?=/|$)", Pattern.CASE_INSENSITIVE);

    private record Route(String method, Pattern path, String pattern, List<@Nullable String> refused) {}

    private final List<Route> routes = new ArrayList<>();
    private final List<String> mounts = new ArrayList<>();
    private final Set<String> seen = ConcurrentHashMap.newKeySet();

    RouteLabels() {
        JsonNode root;
        try (InputStream in = RouteLabels.class.getResourceAsStream("/metrics/route-labels.json")) {
            if (in == null) {
                throw new IllegalStateException("metrics/route-labels.json is missing");
            }
            root = JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        root.get("mounts").forEach(m -> mounts.add(m.asString()));
        for (JsonNode r : root.get("routes")) {
            String pattern = r.get("pattern").asString();
            List<@Nullable String> refused = new ArrayList<>();
            r.path("refused").forEach(v -> refused.add(v.isNull() ? null : v.asString()));
            routes.add(new Route(r.get("method").asString(), compile(pattern), pattern, refused));
        }
    }

    /** Express: case-insensitive, a trailing slash optional, {@code :name} one segment. */
    private static Pattern compile(String pattern) {
        String bare = pattern.endsWith("/") ? pattern.substring(0, pattern.length() - 1) : pattern;
        StringBuilder regex = new StringBuilder();
        int last = 0;
        var m = PARAM.matcher(bare);
        while (m.find()) {
            regex.append(Pattern.quote(bare.substring(last, m.start()))).append("[^/]+");
            last = m.end();
        }
        regex.append(Pattern.quote(bare.substring(last))).append("/?");
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE);
    }

    /**
     * @param path the request's path as sent, without the query
     * @param refusedStep the chain step that answered in place of the route, or null
     */
    String label(String method, String path, @Nullable Integer refusedStep) {
        return cap(normalize(pattern(method, path, refusedStep)));
    }

    /** A request a layer before routing answered; passed on as an error, it carries the API mount Express had set. */
    String unrouted(String path, boolean asError) {
        var api = API.matcher(path);
        return cap(asError && api.find() ? normalize(api.group() + "/**") : UNKNOWN);
    }

    /** normalizeUri: {@code /api/v1} folded into {@code /api} (in that case only, as Node's regex has it). */
    private static String normalize(String pattern) {
        return V1.matcher(pattern).replaceFirst("/api");
    }

    /** As Express builds it: the mount as the request spelled it ({@code req.baseUrl}), then the route's own path. */
    private String pattern(String method, String path, @Nullable Integer refusedStep) {
        String verb = "HEAD".equals(method) ? "GET" : method;
        boolean versioned = SENT_V1.matcher(path).find();
        int extra = versioned ? 3 : 0;
        String plain = versioned ? path.substring(0, 4) + path.substring(7) : path;
        for (Route r : routes) {
            if (r.method().equals(verb) && r.path().matcher(plain).matches()) {
                String refusedAs =
                        refusedStep == null || refusedStep >= r.refused().size()
                                ? null
                                : r.refused().get(refusedStep);
                String pattern = refusedAs == null ? r.pattern() : refusedAs;
                int base = mountLength(pattern);
                return path.substring(0, base + extra) + pattern.substring(base);
            }
        }
        for (String mount : mounts) {
            if ((plain.toLowerCase(java.util.Locale.ROOT) + "/").startsWith(mount + "/")) {
                return path.substring(0, mount.length() + extra) + "/**";
            }
        }
        return UNKNOWN;
    }

    private int mountLength(String pattern) {
        for (String mount : mounts) {
            if (pattern.startsWith(mount + "/")) {
                return mount.length();
            }
        }
        return 0;
    }

    String cap(String uri) {
        if (seen.contains(uri)) {
            return uri;
        }
        if (seen.size() >= MAX_URIS) {
            return "OTHER";
        }
        seen.add(uri);
        return uri;
    }
}
