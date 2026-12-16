package com.mallakhamb.modules.walkin.application;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import com.mallakhamb.platform.json.JsJson;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.body.V8Json;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * services/walk-in/ocr.client.js: the walk-in desk's OCR sidecar (ocr/). No {@code OCR_URL} means OCR is off, not
 * broken; a set {@code OCR_TOKEN} is sent as a Bearer token.
 */
@Component
public class OcrClient {

    private static final Duration HEALTH_TIMEOUT = Duration.ofMillis(5000);

    /** {@code MAX_WAITING}: reads kept in line behind the one being read; any more are refused as busy. */
    static final int MAX_WAITING = 3;

    private static final String BUSY = "The form reader is busy. Try again in a moment.";

    private final String url;
    private final String token;
    private final Duration readTimeout;
    // the sidecar reads one page at a time (one core): one read through, MAX_WAITING more in line, per process
    private final Semaphore slot = new Semaphore(1, true);
    private final AtomicInteger waiting = new AtomicInteger();

    OcrClient(AppProperties properties) {
        this.url = properties.ocr().url().replaceAll("/+$", "");
        this.token = properties.ocr().token();
        this.readTimeout = Duration.ofMillis(properties.ocr().timeoutMs());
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
        // a client per check: the JDK retries a GET once on a reused connection that drops, fetch() does not.
        // fetch() follows redirects.
        try (HttpClient http = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .build()) {
            // built inside the try: a bad OCR_URL or token is "fetch failed", as in Node, not a 500
            HttpRequest.Builder request =
                    HttpRequest.newBuilder(URI.create(url + "/health")).GET().timeout(HEALTH_TIMEOUT);
            if (!token.isEmpty()) {
                request.header("Authorization", "Bearer " + token);
            }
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

    /**
     * {@code readPage(image, pages, { pageHint })}: the sidecar's reading of one photographed page. Throws 503
     * {@code OCR_UNAVAILABLE} or {@code OCR_BUSY}, or 422 {@code OCR_UNREADABLE} with the sidecar's own words.
     */
    public @Nullable Object readPage(byte[] image, List<?> pages, @Nullable Object pageHint) {
        if (!enabled()) {
            throw unavailable("The form reader is not set up on this server. Enter the form by hand.");
        }
        acquire();
        try {
            Map<String, @Nullable Object> payload = new LinkedHashMap<>();
            payload.put("image", Base64.getEncoder().encodeToString(image));
            payload.put("pages", pages);
            payload.put("pageHint", JsValues.truthy(pageHint) ? pageHint : null);
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url + "/v1/read"))
                    .POST(HttpRequest.BodyPublishers.ofString(JsJson.stringify(payload)))
                    .header("Content-Type", "application/json")
                    .timeout(readTimeout);
            if (!token.isEmpty()) {
                request.header("Authorization", "Bearer " + token);
            }
            HttpResponse<String> res;
            try (HttpClient http = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.ALWAYS)
                    .build()) {
                res = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            }
            Object body = parse(res.body());
            int status = res.statusCode();
            if (status == 429 || status == 503) {
                throw ApiException.of(ErrorCode.OCR_BUSY, BUSY, Map.of());
            }
            if (status < 200 || status >= 300) {
                // 422 is a reading problem (no markers, wrong form): its words tell the admin what to re-take
                Object error = JsValues.get(body, "error");
                String message = JsValues.truthy(error) ? JsValues.string(error) : "The form reader answered " + status;
                if (status == 422) {
                    throw body instanceof Map<?, ?> m && m.containsKey("reason")
                            ? ApiException.of(
                                    ErrorCode.OCR_UNREADABLE,
                                    message,
                                    Collections.singletonMap("reason", m.get("reason")))
                            : ApiException.withUndefinedDetails(ErrorCode.OCR_UNREADABLE, message);
                }
                throw unavailable(message);
            }
            return body;
        } catch (IOException | IllegalArgumentException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw unavailable("The form reader could not be reached. Enter the form by hand, or try again.");
        } finally {
            slot.release();
        }
    }

    /** {@code _slot()}: through at once when free, in line when up to MAX_WAITING wait, else busy. */
    private void acquire() {
        if (slot.tryAcquire()) {
            return;
        }
        if (waiting.incrementAndGet() > MAX_WAITING) {
            waiting.decrementAndGet();
            throw ApiException.of(ErrorCode.OCR_BUSY, BUSY, Map.of());
        }
        try {
            slot.acquireUninterruptibly();
        } finally {
            waiting.decrementAndGet();
        }
    }

    private static ApiException unavailable(String message) {
        return ApiException.of(ErrorCode.OCR_UNAVAILABLE, message, Map.of());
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
