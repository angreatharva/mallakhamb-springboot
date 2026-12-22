package com.mallakhamb.modules.notification.infrastructure;

import com.mallakhamb.modules.notification.application.EmailService;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import com.mallakhamb.platform.config.AppProperties;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * gmail-api.adapter.js: the mailbox's OAuth refresh token traded for an access token (kept until a minute before it
 * runs out), then the message sent as base64url MIME over HTTPS. Nodemailer's MailComposer is not ported: the message
 * is a plain multipart/alternative (text, then HTML, each base64), which is what a mail client needs.
 */
public final class GmailApiProvider implements EmailService.Provider {

    private static final Logger log = LoggerFactory.getLogger(GmailApiProvider.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final long EXPIRY_MARGIN_MS = 60_000;

    private final AppProperties.Email.GmailApi config;
    private final String tokenUrl;
    private final String sendUrl;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private @Nullable String accessToken;
    private long accessTokenExpiresAt;

    public GmailApiProvider(AppProperties.Email.GmailApi config) {
        this(
                config,
                "https://oauth2.googleapis.com/token",
                "https://gmail.googleapis.com/gmail/v1/users/me/messages/send");
    }

    /** For tests: other endpoints. */
    GmailApiProvider(AppProperties.Email.GmailApi config, String tokenUrl, String sendUrl) {
        this.config = config;
        this.tokenUrl = tokenUrl;
        this.sendUrl = sendUrl;
        if (config.clientId().isEmpty()
                || config.clientSecret().isEmpty()
                || config.refreshToken().isEmpty()
                || config.user().isEmpty()) {
            throw new IllegalStateException(
                    "Gmail API adapter is missing configuration: clientId, clientSecret, refreshToken and user are"
                            + " required");
        }
        if (!config.refreshToken().startsWith("1//") || config.refreshToken().matches(".*[\\s\"'\\\\].*")) {
            log.warn("GMAIL_REFRESH_TOKEN looks malformed: Google refresh tokens start with \"1//\" and contain no"
                    + " spaces, quotes or backslashes.");
        }
    }

    private static String form(String key, String value) {
        return key + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private synchronized String accessToken() throws Exception {
        if (accessToken != null && System.currentTimeMillis() < accessTokenExpiresAt - EXPIRY_MARGIN_MS) {
            return accessToken;
        }
        String body = String.join(
                "&",
                form("client_id", config.clientId()),
                form("client_secret", config.clientSecret()),
                form("refresh_token", config.refreshToken()),
                form("grant_type", "refresh_token"));
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(tokenUrl))
                        .timeout(TIMEOUT)
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode json = parse(response.body());
        if (response.statusCode() / 100 != 2 || !json.hasNonNull("access_token")) {
            String error = json.path("error").asString(String.valueOf(response.statusCode()));
            String hint = "invalid_grant".equals(error)
                    ? " (refresh token revoked or expired: run `npm run gmail:token` again and update"
                            + " GMAIL_REFRESH_TOKEN)"
                    : "";
            throw new IllegalStateException("Gmail token refresh failed: " + error + hint);
        }
        accessToken = json.get("access_token").asString();
        long expiresIn = json.path("expires_in").asLong(3600);
        accessTokenExpiresAt = System.currentTimeMillis() + (expiresIn > 0 ? expiresIn : 3600) * 1000;
        return accessToken;
    }

    private static JsonNode parse(String body) {
        try {
            return JSON.readTree(body);
        } catch (RuntimeException e) {
            return JSON.createObjectNode();
        }
    }

    /** RFC 2047 for a header value that is not plain ASCII. */
    private static String header(String value) {
        return value.chars().allMatch(c -> c >= 32 && c < 127)
                ? value
                : "=?UTF-8?B?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    private static String part(String type, String content) {
        return "Content-Type: " + type + "; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n"
                + Base64.getMimeEncoder().encodeToString(content.getBytes(StandardCharsets.UTF_8)) + "\r\n";
    }

    /** The message: From (the mailbox), To, Subject, and the text and HTML as alternatives. */
    String mime(String to, Email email) {
        String boundary = "--_mallakhamb_" + UUID.randomUUID();
        return "From: " + config.user() + "\r\nTo: " + to + "\r\nSubject: " + header(email.subject())
                + "\r\nMIME-Version: 1.0\r\nContent-Type: multipart/alternative; boundary=\"" + boundary + "\"\r\n\r\n"
                + "--" + boundary + "\r\n" + part("text/plain", email.text())
                + "--" + boundary + "\r\n" + part("text/html", email.html())
                + "--" + boundary + "--\r\n";
    }

    @Override
    public String send(String to, Email email) throws Exception {
        String raw = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(mime(to, email).getBytes(StandardCharsets.UTF_8));
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create(sendUrl))
                        .timeout(TIMEOUT)
                        .header("Authorization", "Bearer " + accessToken())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                JSON.writeValueAsString(java.util.Map.of("raw", raw))))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode json = parse(response.body());
        if (response.statusCode() / 100 != 2) {
            if (response.statusCode() == 401) {
                synchronized (this) {
                    accessToken = null;
                }
            }
            throw new EmailService.ProviderRefusedException(
                    response.statusCode(),
                    ("Gmail API send failed: " + response.statusCode() + " "
                                    + json.path("error").path("message").asString(""))
                            .trim());
        }
        log.atInfo().log("Email sent via Gmail API");
        return json.path("id").asString("");
    }

    /** verifyConfiguration: a fresh token, or false. */
    @Override
    public boolean verify() {
        try {
            synchronized (this) {
                accessToken = null;
            }
            accessToken();
            return true;
        } catch (Exception e) {
            log.atError().addKeyValue("error", e.getMessage()).log("Gmail API verification failed");
            return false;
        }
    }
}
