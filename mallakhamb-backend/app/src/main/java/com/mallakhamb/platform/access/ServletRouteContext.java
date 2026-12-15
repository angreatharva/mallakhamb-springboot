package com.mallakhamb.platform.access;

import com.mallakhamb.platform.security.auth.Principal;
import com.mallakhamb.platform.web.body.BodyParserFilter;
import com.mallakhamb.platform.web.query.NodeQuery;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.web.servlet.HandlerMapping;

/** {@link RouteContext} over a servlet request: the principal, the parsed body and query, Spring's path variables. */
final class ServletRouteContext implements RouteContext {

    /** Request attribute: {@code req.competitionId}. */
    static final String COMPETITION_ID = ServletRouteContext.class.getName() + ".competitionId";

    private final HttpServletRequest request;

    ServletRouteContext(HttpServletRequest request) {
        this.request = request;
    }

    @Override
    public @Nullable Map<String, Object> user() {
        Principal p = Principal.of(request);
        return p == null ? null : p.user();
    }

    @Override
    public @Nullable String userType() {
        Principal p = Principal.of(request);
        return p == null ? null : p.userType();
    }

    @Override
    public @Nullable String header(String name) {
        var values = Collections.list(request.getHeaders(name));
        return values.isEmpty() ? null : String.join(", ", values);
    }

    @Override
    public @Nullable Object body() {
        return request.getAttribute(BodyParserFilter.BODY);
    }

    @Override
    public Map<String, Object> query() {
        return NodeQuery.of(request);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, String> params() {
        Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        return vars instanceof Map<?, ?> m ? (Map<String, String>) m : Map.of();
    }

    @Override
    public List<Map<String, Object>> judgeAssignments() {
        Principal p = Principal.of(request);
        return p == null ? List.of() : p.judgeAssignments();
    }

    @Override
    public String method() {
        return request.getMethod();
    }

    @Override
    public @Nullable Object competitionId() {
        return request.getAttribute(COMPETITION_ID);
    }

    @Override
    public void competitionId(@Nullable Object id) {
        request.setAttribute(COMPETITION_ID, id);
    }
}
