package com.mallakhamb.modules.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code contract/email-templates.json} (tools/node/contract/email-templates.js): Node's own renders, byte for byte. */
class EmailTemplatesNodeParityTest {

    @Test
    void everyTemplateRendersAsNodes() throws Exception {
        JsonNode root = JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "email-templates.json")));
        int checked = 0;
        for (JsonNode c : root.get("cases")) {
            JsonNode d = c.get("data");
            EmailTemplates.Email email = switch (c.get("template").asString()) {
                case "otp" ->
                    EmailTemplates.otp(
                            d.get("otp").asString(),
                            d.get("userName").asString(),
                            d.get("expiryMinutes").asInt());
                case "password-reset" ->
                    EmailTemplates.passwordReset(d.get("userName").asString());
                default ->
                    d.has("actionUrl")
                            ? EmailTemplates.notification(
                                    d.get("userName").asString(),
                                    d.get("title").asString(),
                                    d.get("message").asString(),
                                    d.get("actionUrl").asString(),
                                    d.get("actionText").asString())
                            : EmailTemplates.notification(
                                    d.get("userName").asString(),
                                    d.get("title").asString(),
                                    d.get("message").asString());
            };
            JsonNode out = c.get("out");
            String what = c.get("template").asString() + " " + d;
            assertThat(email.subject())
                    .as(what + " subject")
                    .isEqualTo(out.get("subject").asString());
            assertThat(email.text())
                    .as(what + " text")
                    .isEqualTo(out.get("text").asString());
            assertThat(email.html())
                    .as(what + " html")
                    .isEqualTo(out.get("html").asString());
            checked++;
        }
        assertThat(checked).isEqualTo(10);
    }
}
