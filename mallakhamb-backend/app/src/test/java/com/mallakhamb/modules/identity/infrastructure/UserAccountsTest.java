package com.mallakhamb.modules.identity.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The lookups UserAccounts makes are the ones {@code contract/mongoose-writes.json} replays through Node's models (and
 * MongooseCompatMongoTest through Java's), and the user types resolve as user-repository-resolver.js resolves them.
 */
class UserAccountsTest {

    private static JsonNode oracleCase(String name) throws Exception {
        JsonNode root = JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of(System.getProperty("contract.dir"), "mongoose-writes.json")));
        for (JsonNode c : root.get("cases")) {
            if (c.get("name").asString().equals(name)) {
                return c;
            }
        }
        throw new AssertionError("no case " + name);
    }

    @Test
    void loginLookupsAreTheOraclesFilters() throws Exception {
        JsonNode player = oracleCase("find: player own email skips the guardian copy");
        assertThat(new Document(UserAccounts.emailFilter("Player", "KID@x.test")).toJson())
                .isEqualTo(Document.parse(player.get("args").get(0).asString()).toJson());
        assertThat(Document.parse(player.get("args").get(1).asString()).getString("select"))
                .isEqualTo(UserAccounts.LOGIN_SELECT);
        JsonNode admin = oracleCase("find: admin login lookup");
        assertThat(new Document(UserAccounts.emailFilter("Admin", "Admin@X.test")).toJson())
                .isEqualTo(Document.parse(admin.get("args").get(0).asString()).toJson());
    }

    @Test
    void userTypesResolveAsNode() {
        assertThat(UserAccounts.modelFor("player")).isEqualTo("Player");
        assertThat(UserAccounts.modelFor("Coach")).isEqualTo("Coach");
        assertThat(UserAccounts.modelFor("admin")).isEqualTo("Admin");
        assertThat(UserAccounts.modelFor("superadmin")).isEqualTo("Admin");
        assertThat(UserAccounts.modelFor("JUDGE")).isEqualTo("JudgeAccount");
        assertThatThrownBy(() -> UserAccounts.modelFor("scorer")).hasMessage("Invalid user type: scorer");
        assertThatThrownBy(() -> UserAccounts.modelFor(7)).hasMessage("userType.toLowerCase is not a function");
        assertThatThrownBy(() -> UserAccounts.emailFilter("Coach", 7))
                .hasMessage("email.toLowerCase is not a function");
    }
}
