package com.mallakhamb.platform.security.csrf;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.security.AuthCookies;
import com.mallakhamb.platform.security.NodeCookies;
import com.mallakhamb.platform.web.ApiController;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * {@code GET /api/csrf-token} (routes/index.js {@code csrfTokenHandler}): a fresh signed token, as the
 * {@code csrf-token} cookie (readable by scripts, 24 hours; Secure and SameSite=None only when NODE_ENV is
 * {@code production}, as Node reads {@code process.env.NODE_ENV} here) and in the body, which is
 * {@code { success, csrfToken }}, not the usual envelope. The SPA reads the body: it cannot read another site's
 * cookies.
 */
@ApiController
public class CsrfTokenController {

    private final CsrfTokens tokens;
    private final Clock clock;
    private final boolean production;

    public CsrfTokenController(CsrfTokens tokens, Clock clock, AppProperties properties) {
        this.tokens = tokens;
        this.clock = clock;
        this.production = "production".equals(properties.server().nodeEnv());
    }

    @GetMapping("/csrf-token")
    Map<String, Object> token(HttpServletResponse response) {
        String token = tokens.generate();
        AuthCookies.Policy policy = AuthCookies.crossSitePolicy(production);
        NodeCookies.set(
                response,
                clock,
                CsrfFilter.COOKIE,
                token,
                new NodeCookies.Options(CsrfTokens.TTL_MS, "/", false, policy.secure(), policy.sameSite()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("csrfToken", token);
        return body;
    }
}
