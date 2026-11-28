package com.mallakhamb.platform.web.query;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * {@code req.query}, parsed once per request and kept as a request attribute (mongo-sanitize then works on it, as in
 * Node). Express parses it with {@code qs.parse(raw, { allowPrototypes: true, arrayLimit: 1000 })} ({@link Qs}, K58):
 * nested keys, arrays, and qs's limits, as Node has them.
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

    /** {@code qs.parse(raw, { allowPrototypes: true, arrayLimit: 1000 })}: {@link Qs}. */
    static Map<String, Object> parse(@Nullable String raw) {
        return Qs.parse(raw);
    }
}
