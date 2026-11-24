package com.mallakhamb.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.kernel.vocabulary.JudgeSeat;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.json.JsonMapper;

/** The application's own JsonMapper uses the kernel module (no database needed: Mongo connects lazily). */
@SpringBootTest
class PlatformConversionsWiringTest {

    @Autowired
    JsonMapper mapper;

    @Test
    void applicationMapperRendersKernelTypesAndNumbersAsNode() {
        assertThat(mapper.writeValueAsString(Map.of("seat", JudgeSeat.JUDGE_1, "mark", 9.0)))
                .contains("\"seat\":\"Judge 1\"")
                .contains("\"mark\":9");
    }
}
