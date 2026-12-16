package com.mallakhamb.modules.walkin.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.mallakhamb.engines.rulebook.RulebookRegistry;
import com.mallakhamb.platform.json.KernelJacksonModule;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** FormLayout against Node's buildFormLayout() (contract/form-layout.json, written by contract/walkinpdf.js). */
class FormLayoutTest {

    private static final JsonMapper JSON =
            JsonMapper.builder().addModule(new KernelJacksonModule()).build();

    @Test
    void sameJsonAsNode() throws Exception {
        String node = Files.readString(Path.of(System.getProperty("contract.dir"), "form-layout.json"));
        String java =
                JSON.writeValueAsString(FormLayout.build(RulebookRegistry.load().current()));
        assertThat(java).isEqualTo(JSON.writeValueAsString(JSON.readTree(node)));
    }
}
