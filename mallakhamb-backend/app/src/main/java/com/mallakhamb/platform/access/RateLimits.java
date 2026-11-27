package com.mallakhamb.platform.access;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * A rate limiter step of a route's chain ({@code auth}, {@code user}, {@code judgeLogin}, {@code account.*}): true
 * to go on, false when it has answered (429). Until the limiters are ported (slice 5e), {@link #NONE} lets every
 * request through.
 */
@FunctionalInterface
public interface RateLimits {

    boolean allow(String limiter, HttpServletRequest request, HttpServletResponse response) throws IOException;

    RateLimits NONE = (limiter, request, response) -> true;
}
