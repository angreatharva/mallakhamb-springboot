package com.mallakhamb.modules.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.platform.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** gmail-api.adapter.js against a fake Google: the token traded once and reused, the message sent, a 401 forgets it. */
class GmailApiProviderTest {

    private HttpServer server;
    private final List<String> tokenBodies = new ArrayList<>();
    private final List<String> sends = new ArrayList<>();
    private final AtomicInteger sendStatus = new AtomicInteger(200);
    private GmailApiProvider gmail;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> {
            tokenBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = ("{\"access_token\":\"tok-" + tokenBodies.size() + "\",\"expires_in\":3600}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.createContext("/send", ex -> {
            sends.add(ex.getRequestHeaders().getFirst("Authorization") + " "
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = (sendStatus.get() == 200 ? "{\"id\":\"m1\"}" : "{\"error\":{\"message\":\"bad\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(sendStatus.get(), body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        gmail = new GmailApiProvider(
                new AppProperties.Email.GmailApi("cid", "secret", "1//refresh", "meet@x.io"),
                base + "/token",
                base + "/send");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void sendsWithOneTokenAndAReadableMessage() throws Exception {
        EmailTemplates.Email email = EmailTemplates.notification("Pia", "Your Player ID", "Pia One: pia.one.010110");
        assertThat(gmail.send("kid@x.io", email)).isEqualTo("m1");
        assertThat(gmail.send("kid@x.io", email)).isEqualTo("m1");
        assertThat(tokenBodies)
                .containsExactly(
                        "client_id=cid&client_secret=secret&refresh_token=1%2F%2Frefresh&grant_type=refresh_token");
        assertThat(sends).hasSize(2).allMatch(s -> s.startsWith("Bearer tok-1 {\"raw\":\""));
        String raw = JsonMapper.builder()
                .build()
                .readTree(sends.getFirst().substring("Bearer tok-1 ".length()))
                .get("raw")
                .asString();
        String mime = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
        assertThat(mime)
                .contains("From: meet@x.io\r\nTo: kid@x.io\r\nSubject: Your Player ID - Mallakhamb Competition\r\n")
                .contains("Content-Type: multipart/alternative")
                .contains("Content-Type: text/plain; charset=utf-8")
                .contains("Content-Type: text/html; charset=utf-8");
    }

    @Test
    void aRefusedSendThrowsAndA401ForgetsTheToken() throws Exception {
        EmailTemplates.Email email = EmailTemplates.passwordReset("Ada");
        sendStatus.set(401);
        assertThatThrownBy(() -> gmail.send("a@x.io", email)).hasMessage("Gmail API send failed: 401 bad");
        sendStatus.set(200);
        gmail.send("a@x.io", email);
        assertThat(tokenBodies).hasSize(2); // a fresh token after the 401
        assertThat(sends.getLast()).startsWith("Bearer tok-2 ");
    }

    @Test
    void verifyTradesAFreshToken() {
        assertThat(gmail.verify()).isTrue();
        assertThat(gmail.verify()).isTrue();
        assertThat(tokenBodies).hasSize(2);
        server.stop(0);
        assertThat(gmail.verify()).isFalse();
    }

    @Test
    void aNonAsciiSubjectIsEncoded() {
        String mime = gmail.mime("a@x.io", EmailTemplates.notification("Pia", "Pune — Open", "x"));
        assertThat(mime).contains("Subject: =?UTF-8?B?");
    }
}
