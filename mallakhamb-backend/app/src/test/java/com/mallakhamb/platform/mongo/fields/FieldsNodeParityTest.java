package com.mallakhamb.platform.mongo.fields;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Every generated {@code <Model>Fields} class against Node's schema paths (node-fields.tsv, written by gen-fields). */
class FieldsNodeParityTest {

    @Test
    void everySchemaPathOfEveryModel() throws Exception {
        List<String[]> rows;
        try (InputStream in = getClass().getResourceAsStream("/node-fields.tsv")) {
            assertThat(in).as("node-fields.tsv (npm run gen:fields)").isNotNull();
            rows = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .map(l -> l.split("\t", -1))
                    .toList();
        }
        Map<String, String> collections =
                rows.stream().filter(r -> r[0].equals("collection")).collect(Collectors.toMap(r -> r[1], r -> r[2]));
        assertThat(collections).hasSize(25);
        for (var model : collections.entrySet()) {
            Class<?> type = Class.forName(getClass().getPackageName() + "." + model.getKey() + "Fields");
            Map<String, String> java = new TreeMap<>();
            for (Field f : type.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) && f.getType() == String.class) {
                    java.put(f.getName(), (String) f.get(null));
                }
            }
            Map<String, String> node = new TreeMap<>(rows.stream()
                    .filter(r -> r[0].equals("path") && r[1].equals(model.getKey()))
                    .collect(Collectors.toMap(r -> r[3], r -> r[2])));
            node.put("COLLECTION", model.getValue());
            assertThat(java).as(model.getKey()).isEqualTo(node);
        }
        assertThat(Arrays.stream(CompetitionFields.class.getDeclaredFields()).count())
                .isGreaterThan(20);
        assertThat(CompetitionFields.REGISTERED_TEAMS_IS_SUBMITTED).isEqualTo("registeredTeams.isSubmitted");
    }
}
