package com.mallakhamb.platform.access.limits;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.web.ApiController;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The limiters in the route chain, in production (RATE_LIMIT_ENABLED defaults on there): Node's coach login chain
 * is account.failedLogin, auth, user; the per-IP auth limiter refuses the eleventh attempt in 15 minutes with its 429
 * and headers, and counts by {@code req.ip} (the X-Forwarded-For entry the proxy appended).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.example.test",
            "EMAIL_PROVIDER=none",
            "MONGODB_URI=mongodb://127.0.0.1:27120/twin_test_limits_e2e"
        })
@Import(LimitsHttpTest.Login.class)
class LimitsHttpTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    /**
     * A route with the coach login's limiters while the account limiter is off (auth, user): POST
     * /api/players/register (registerPlayer, not ported yet: I6a-2 ports it, and this stand-in moves to a route still
     * unported with the same limiters).
     */
    @ApiController
    static class Login {
        @PostMapping("/players/register")
        Map<String, Object> login() {
            return Map.of("success", true);
        }
    }

    private HttpResponse<String> login(String clientIp) throws Exception {
        return HTTP.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/players/register"))
                        .header("X-Forwarded-Proto", "https")
                        .header("X-Forwarded-For", clientIp)
                        .header("Cookie", "csrf-token=t")
                        .header("X-CSRF-Token", "t")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"c@x.io\",\"password\":\"p\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void theEleventhLoginFromOneClientIsRefusedAsNodeRefusesIt() throws Exception {
        for (int i = 1; i <= 10; i++) {
            HttpResponse<String> r = login("198.51.100.20");
            assertThat(r.statusCode()).as("attempt " + i).isEqualTo(200);
            assertThat(r.headers().firstValue("RateLimit-Remaining")).hasValue(String.valueOf(10 - i));
            assertThat(r.headers().firstValue("RateLimit-Policy")).hasValue("10;w=900");
        }
        HttpResponse<String> refused = login("198.51.100.20");
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.body())
                .isEqualTo("{\"success\":false,\"error\":{\"message\":\"Too many authentication attempts, please try "
                        + "again later\",\"code\":\"AUTH_RATE_LIMIT_EXCEEDED\"}}");
        assertThat(refused.headers().firstValue("Retry-After")).hasValue("900");
        assertThat(login("198.51.100.21").statusCode()).as("another client").isEqualTo(200);
    }
}
