package com.mallakhamb.modules.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import com.mallakhamb.platform.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** resend.adapter.js against a fake Resend: the Bearer key and the JSON body sent, a refusal fails the send. */
class ResendProviderTest {

    private HttpServer server;
    private final List<String> sends = new ArrayList<>();
    private final AtomicInteger status = new AtomicInteger(200);
    private ResendProvider resend;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/emails", ex -> {
            sends.add(ex.getRequestHeaders().getFirst("Authorization") + " "
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = (status.get() == 200 ? "{\"id\":\"re_1\"}" : "{\"message\":\"domain not verified\"}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status.get(), body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        resend = new ResendProvider(
                new AppProperties.Email.Resend("re_key", "meet@x.io"),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/emails");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void sendsTheMessageAndReturnsItsId() throws Exception {
        assertThat(resend.send("kid@x.test", new Email("Hi", "plain", "<b>x</b>")))
                .isEqualTo("re_1");
        assertThat(sends)
                .containsExactly("Bearer re_key {\"from\":\"meet@x.io\",\"to\":\"kid@x.test\",\"subject\":\"Hi\","
                        + "\"text\":\"plain\",\"html\":\"<b>x</b>\"}");
        assertThat(resend.verify()).isTrue();
    }

    @Test
    void aRefusalFailsTheSend() {
        status.set(403);
        assertThatThrownBy(() -> resend.send("kid@x.test", new Email("Hi", "t", "h")))
                .hasMessage("Resend send failed: 403 domain not verified");
    }

    @Test
    void aKeyIsRequired() {
        assertThatThrownBy(() -> new ResendProvider(new AppProperties.Email.Resend("", "meet@x.io")))
                .hasMessage("Resend API key is required");
    }
}
