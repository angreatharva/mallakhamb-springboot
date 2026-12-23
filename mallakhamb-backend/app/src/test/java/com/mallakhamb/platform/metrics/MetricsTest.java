package com.mallakhamb.platform.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.platform.config.NodeEnv;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class MetricsTest {

    /** registry.js ALLOWED_LABEL_NAMES, the application's part of it. */
    private static final Set<String> ALLOWED = Set.of(
            "method",
            "uri",
            "status",
            "outcome",
            "command",
            "collection",
            "reason",
            "event",
            "role",
            "provider",
            "version",
            "service",
            "node",
            "le",
            "kind");

    private static final Pattern LABEL = Pattern.compile("[{,]([A-Za-z_]+)=\"");

    private static String scrape(Metrics metrics) {
        return new String(metrics.scrape(), StandardCharsets.UTF_8);
    }

    @Test
    void applicationMetricsCarryOnlyAllowedLabelsAndValues() {
        Metrics metrics = new Metrics(new NodeEnv(Map.of("GIT_COMMIT", "0123456789")));
        metrics.httpRequest("get", "/api/health/", 499, 0.02);
        metrics.mongoCommand("shutdown", "players", false, 0.001);
        for (int i = 0; i < 70; i++) {
            metrics.mongoCommand("find", "c" + i, true, 0.001);
        }
        metrics.poolCheckoutFailed("surprise");
        metrics.poolConnection(-1);
        metrics.socketEvent("scores_saved").accept(true);
        metrics.login("root", "maybe");
        metrics.paymentWebhook("someone@x.test", "processed");
        metrics.emailSent("smtp.example", true);
        metrics.certificateDownloaded(true);
        metrics.certificatesIssued(3);

        String text = scrape(metrics);
        String app = Arrays.stream(text.split("\n"))
                .filter(l -> !l.startsWith("jvm_") && !l.startsWith("process_") && !l.startsWith("#"))
                .collect(java.util.stream.Collectors.joining("\n"));
        List<String> names =
                LABEL.matcher(app).results().map(m -> m.group(1)).distinct().toList();
        assertThat(ALLOWED).containsAll(names);
        assertThat(app)
                .doesNotContain("someone@x.test", "surprise", "root", "shutdown")
                .contains("outcome=\"UNKNOWN\",status=\"499\"")
                .contains("app_info{version=\"0123456\",service=\"mallakhamb-api\"")
                .contains("collection=\"other\"")
                .contains("mongodb_driver_pool_size 0")
                .contains("mallakhamb_certificates_issued_total 3");
        assertThat(text)
                .contains("process_cpu_seconds_total ", "process_start_time_seconds ", "jvm_memory_used_bytes{");
    }

    @Test
    void theTokenCheck() {
        List<String> tokens = List.of("one", "two");
        assertThat(MetricsToken.matches("Bearer two", tokens)).isTrue();
        assertThat(MetricsToken.matches("basic Z3JhZmFuYTpvbmU=", tokens)).isTrue();
        assertThat(MetricsToken.matches("Basic b25l", tokens)).isFalse(); // no colon
        assertThat(MetricsToken.matches("Bearer three", tokens)).isFalse();
        assertThat(MetricsToken.matches("one", tokens)).isFalse();
        assertThat(MetricsToken.matches(null, tokens)).isFalse();
        assertThat(MetricsToken.matches("Bearer one", List.of())).isFalse();
    }
}
