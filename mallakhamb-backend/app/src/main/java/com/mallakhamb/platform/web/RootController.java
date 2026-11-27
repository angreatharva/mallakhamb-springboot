package com.mallakhamb.platform.web;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Node's {@code GET /} (infrastructure/createApp.js): who this is and where its liveness probe lives. No envelope. */
@RestController
public class RootController {

    @JsonPropertyOrder({"service", "status", "health"})
    public record Root(String service, String status, String health) {}

    private static final Root ROOT = new Root("mallakhamb-api", "ok", "/api" + ApiRoutes.HEALTH_LIVE);

    @GetMapping("/")
    Root root() {
        return ROOT;
    }
}
