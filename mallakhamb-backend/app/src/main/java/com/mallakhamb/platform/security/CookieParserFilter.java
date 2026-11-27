package com.mallakhamb.platform.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** createApp's {@code cookieParser()}: {@code req.cookies} as the request attribute {@link NodeCookies#ATTRIBUTE}. */
public class CookieParserFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        request.setAttribute(NodeCookies.ATTRIBUTE, NodeCookies.parse(NodeCookies.header(request)));
        chain.doFilter(request, response);
    }
}
