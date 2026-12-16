package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.web.body.V8Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * services/walk-in/ocr.client.js: the walk-in desk's OCR sidecar (ocr/). No {@code OCR_URL} means OCR is off, not
 * broken; a set {@code OCR_TOKEN} is sent as a Bearer token.
 */
@Component
public class OcrClient {

    private static final Duration HEALTH_TIMEOUT = Duration.ofMillis(5000);

    private final String url;
    private final String token;

    OcrClient(AppProperties properties) {
        this.url = properties.ocr().url().replaceAll("/+$", "");
        this.token = properties.ocr().token();
    }

    public boolean enabled() {
        return !url.isEmpty();
    }

    /** {@code health()}: is the sidecar answering? Never throws. */
    public Map<String, @Nullable Object> health() {
        Map<String, @Nullable Object> out = new LinkedHashMap<>();
        out.put("enabled", enabled());
        if (!enabled()) {
            out.put("healthy", false);
            return out;
        }
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create(url + "/health")).GET().timeout(HEALTH_TIMEOUT);
        if (!token.isEmpty()) {
            request.header("Authorization", "Bearer " + token);
        }
        // a client per check: the JDK retries a GET once on a reused connection that drops, fetch() does not.
        // fetch() follows redirects.
        try (HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .build()) {
            HttpResponse<String> res = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            boolean ok = res.statusCode() >= 200 && res.statusCode() < 300;
            Object detail = parse(res.body());
            out.put("healthy", ok && detail instanceof Map<?, ?> m && "ok".equals(m.get("status")));
            out.put("detail", detail);
        } catch (HttpTimeoutException e) {
            fail(out, "The operation was aborted due to timeout");
        } catch (IOException | IllegalArgumentException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            fail(out, "fetch failed");
        }
        return out;
    }

    /** Node's {@code err.message}: undici's texts for a timeout and for anything else that stops the request. */
    private static void fail(Map<String, @Nullable Object> out, String message) {
        out.put("healthy", false);
        out.put("detail", Map.of("error", message));
    }

    /** {@code res.json().catch(() => ({}))}: JSON.parse's reading, and a body that is not JSON reads as {@code {}}. */
    private static @Nullable Object parse(String body) {
        try {
            return V8Json.parse(body);
        } catch (V8Json.SyntaxError e) {
            return new LinkedHashMap<String, Object>();
        }
    }
}
