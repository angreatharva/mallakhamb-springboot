package com.mallakhamb.platform.access;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What Node's route middleware reads from {@code req}, as the steps see it: the user and user type (after
 * {@code authenticate}), headers, {@code req.body}, {@code req.query}, {@code req.params}, the judge's assignments,
 * the method, and {@code req.competitionId}, which competition scope sets and the lock reads.
 */
public interface RouteContext {

    @Nullable Map<String, Object> user();

    @Nullable String userType();

    /** {@code req.headers[name]} (lower-case name; repeated headers joined with {@code ", "}). */
    @Nullable String header(String name);

    @Nullable Object body();

    Map<String, Object> query();

    Map<String, String> params();

    List<Map<String, Object>> judgeAssignments();

    String method();

    @Nullable Object competitionId();

    void competitionId(@Nullable Object id);
}
