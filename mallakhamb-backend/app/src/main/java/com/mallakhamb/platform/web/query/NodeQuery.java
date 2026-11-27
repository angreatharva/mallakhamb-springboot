package com.mallakhamb.platform.web.query;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code req.query}, parsed once per request and kept as a request attribute (mongo-sanitize then works on it, as in
 * Node). Express parses it with {@code qs.parse(raw, { allowPrototypes: true, arrayLimit: 1000 })}.
 *
 * <p>Provisional (K57): this reads flat keys only, where qs agrees: {@code +} is a space, values are
 * {@code decodeURIComponent}-decoded (kept raw where that throws), a key without {@code =} has the value "", and a
 * repeated key becomes an array. qs's bracket and dot syntax ({@code a[b]=1}, {@code a[]=1}) is kept as a literal key
 * here; the qs port replaces this class.
 */
public final class NodeQuery {

    /** Request attribute: {@code req.query} ({@code Map<String, Object>}). */
    public static final String ATTRIBUTE = NodeQuery.class.getName();

    private NodeQuery() {}

    @SuppressWarnings("unchecked")
    public static Map<String, Object> of(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        Map<String, Object> query = parse(request.getQueryString());
        request.setAttribute(ATTRIBUTE, query);
        return query;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> parse(@Nullable String raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        int count = 0;
        for (String part : raw.split("&", -1)) {
            if (count++ >= 1000) {
                break; // parameterLimit
            }
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            String key = decode(eq == -1 ? part : part.substring(0, eq));
            String value = eq == -1 ? "" : decode(part.substring(eq + 1));
            if (key.isEmpty()) {
                continue;
            }
            Object existing = out.get(key);
            if (existing == null) {
                out.put(key, value);
            } else if (existing instanceof List<?> list) {
                ((List<Object>) list).add(value);
            } else {
                List<Object> list = new ArrayList<>();
                list.add(existing);
                list.add(value);
                out.put(key, list);
            }
        }
        return out;
    }

    /** qs's default decoder: {@code +} to space, then {@code decodeURIComponent}, the raw text where it throws. */
    private static String decode(String s) {
        String spaced = s.replace('+', ' ');
        try {
            return java.net.URLDecoder.decode(spaced.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return spaced;
        }
    }
}
