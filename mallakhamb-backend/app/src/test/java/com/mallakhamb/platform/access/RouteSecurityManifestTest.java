package com.mallakhamb.platform.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** route-security.json (gen-access, from Node's live route guards) against the generated Capability enum. */
class RouteSecurityManifestTest {

    @Test
    void everyOperationHasAKnownCapabilityAndEveryCapabilityIsUsed() throws Exception {
        JsonNode manifest;
        try (InputStream in = getClass().getResourceAsStream("/access/route-security.json")) {
            assertThat(in).isNotNull();
            manifest = JsonMapper.builder().build().readTree(in);
        }
        List<JsonNode> ops = new ArrayList<>();
        manifest.get("operations").forEach(ops::add);
        assertThat(ops).hasSize(376);
        Set<String> ids = new HashSet<>();
        Set<Capability> used = EnumSet.noneOf(Capability.class);
        for (JsonNode op : ops) {
            assertThat(ids.add(op.get("operationId").asString()))
                    .as("unique operationId")
                    .isTrue();
            used.add(Capability.valueOf(op.get("capability").asString()));
            assertThat(op.get("path").asString()).startsWith("/api/");
        }
        assertThat(used).containsExactlyInAnyOrder(Capability.values());
    }

    @Test
    void guardsMatchNodesRules() {
        assertThat(Capability.PUBLIC.requiresAuthentication()).isFalse();
        assertThat(NodeGuard.REQUIRE_ADMIN.roles())
                .containsExactlyInAnyOrder(
                        com.mallakhamb.kernel.vocabulary.Role.ADMIN, com.mallakhamb.kernel.vocabulary.Role.SUPERADMIN);
        assertThat(NodeGuard.REQUIRE_SUPER_ADMIN.refusal().wire()).isEqualTo("SUPER_ADMIN_REQUIRED");
        assertThat(NodeGuard.REQUIRE_SEQUENCE_MANAGER.orSeats()).hasSize(2);
    }
}
