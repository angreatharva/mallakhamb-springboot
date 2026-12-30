package com.mallakhamb.modules.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.modules.notification.infrastructure.EmailTemplates.Email;
import com.mallakhamb.platform.config.AppProperties;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** nodemailer.adapter.js against a loopback SMTP fake (no STARTTLS offered): the log-in, envelope and message. */
class SmtpProviderTest {

    private ServerSocket server;
    private final List<String> commands = Collections.synchronizedList(new ArrayList<>());
    private final StringBuffer data = new StringBuffer();

    @BeforeEach
    void start() throws Exception {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    serve(s);
                } catch (Exception e) {
                    // the test closed the server
                }
            }
        });
    }

    private void serve(Socket s) throws Exception {
        var in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
        var out = new PrintWriter(s.getOutputStream(), true, StandardCharsets.UTF_8);
        out.print("220 fake ESMTP\r\n");
        out.flush();
        for (String line; (line = in.readLine()) != null; ) {
            commands.add(line);
            String verb = line.split(" ")[0].toUpperCase();
            switch (verb) {
                case "EHLO" -> out.print("250-fake\r\n250 AUTH PLAIN\r\n");
                case "AUTH" -> out.print("235 ok\r\n");
                case "DATA" -> {
                    out.print("354 go\r\n");
                    out.flush();
                    for (String d; !(d = in.readLine()).equals("."); ) {
                        data.append(d).append('\n');
                    }
                    out.print("250 queued\r\n");
                }
                case "QUIT" -> {
                    out.print("221 bye\r\n");
                    out.flush();
                    return;
                }
                default -> out.print("250 ok\r\n");
            }
            out.flush();
        }
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
    }

    private SmtpProvider smtp() {
        return smtp(server.getLocalPort());
    }

    private static SmtpProvider smtp(int port) {
        return new SmtpProvider(new AppProperties.Email.Nodemailer("127.0.0.1", port, false, "meet@x.io", "app-pass"));
    }

    @Test
    void logsInAndSendsBothParts() throws Exception {
        String id = smtp().send("kid@x.test", new Email("Your OTP", "code 1234", "<b>1234</b>"));

        assertThat(id).startsWith("<").endsWith(">");
        String plain = Base64.getEncoder().encodeToString("\0meet@x.io\0app-pass".getBytes(StandardCharsets.UTF_8));
        assertThat(commands).anySatisfy(c -> assertThat(c).contains(plain));
        assertThat(commands).contains("MAIL FROM:<meet@x.io>", "RCPT TO:<kid@x.test>");
        assertThat(data.toString())
                .contains("Subject: Your OTP", "multipart/alternative", "text/plain", "text/html", "code 1234");
    }

    @Test
    void verifyConnectsAndLogsIn() {
        assertThat(smtp().verify()).isTrue();
        assertThat(commands).anySatisfy(c -> assertThat(c).startsWith("AUTH"));
    }

    @Test
    void verifyIsFalseWhenNothingListens() throws Exception {
        int port; // one nobody accepts on: closing `server` can still let its waiting accept() answer once
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            port = free.getLocalPort();
        }
        assertThat(smtp(port).verify()).isFalse();
    }
}
