package com.mallakhamb.modules.notification.infrastructure;

import com.mallakhamb.modules.notification.application.EmailService;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import com.mallakhamb.platform.config.AppProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * resend.adapter.js: one POST to Resend's emails API with the key as a Bearer token. Node's SDK (v6) returns an API
 * error instead of throwing, so Node counts a refused send as sent; here a non-2xx answer fails the send (K149).
 */
public final class ResendProvider implements EmailService.Provider {

    private static final Logger log = LoggerFactory.getLogger(ResendProvider.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final AppProperties.Email.Resend config;
    private final String sendUrl;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    public ResendProvider(AppProperties.Email.Resend config) {
        this(config, "https://api.resend.com/emails");
    }

    /** For tests: another endpoint. */
    ResendProvider(AppProperties.Email.Resend config, String sendUrl) {
        if (config.apiKey().isEmpty()) {
            throw new IllegalStateException("Resend API key is required");
        }
        this.config = config;
        this.sendUrl = sendUrl;
    }

    @Override
    public String send(String to, Email email) throws Exception {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("from", config.fromEmail());
        body.put("to", to);
        body.put("subject", email.subject());
        body.put("text", email.text());
        body.put("html", email.html());
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(sendUrl))
                        .timeout(TIMEOUT)
                        .header("Authorization", "Bearer " + config.apiKey())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode json;
        try {
            json = JSON.readTree(response.body());
        } catch (RuntimeException e) {
            json = JSON.createObjectNode();
        }
        if (response.statusCode() / 100 != 2) {
            throw new IllegalStateException(("Resend send failed: " + response.statusCode() + " "
                            + json.path("message").asString(""))
                    .trim());
        }
        log.atInfo().log("Email sent via Resend");
        return json.path("id").asString("");
    }

    /** verifyConfiguration: Node only checks that a key is set. */
    @Override
    public boolean verify() {
        return !config.apiKey().isEmpty();
    }
}
