package com.mallakhamb.platform.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The generated error catalogues against Node's table (node-errors.tsv, written by gen-errors). */
class ErrorCatalogueNodeParityTest {

    private static List<List<String>> rows(String kind) throws IOException {
        try (InputStream in = ErrorCatalogueNodeParityTest.class.getResourceAsStream("/node-errors.tsv")) {
            assertThat(in).as("node-errors.tsv (npm run gen:errors)").isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .map(l -> Arrays.asList(l.split("\t", -1)))
                    .filter(r -> r.getFirst().equals(kind))
                    .toList();
        }
    }

    @Test
    void everyNodeCodeWithItsStatus() throws IOException {
        Map<String, Integer> node =
                rows("code").stream().collect(Collectors.toMap(r -> r.get(1), r -> Integer.parseInt(r.get(2))));
        Map<String, Integer> java =
                Arrays.stream(ErrorCode.values()).collect(Collectors.toMap(ErrorCode::wire, ErrorCode::status));
        assertThat(java).isEqualTo(node);
        assertThat(rows("code"))
                .allSatisfy(r -> assertThat(ErrorCode.valueOf(r.get(1)).inRegistry())
                        .isEqualTo(r.get(3).equals("registry")));
    }

    @Test
    void everyNodeDetailValueWithItsKey() throws IOException {
        Map<String, String> node = rows("detail").stream().collect(Collectors.toMap(r -> r.get(1), r -> r.get(2)));
        Map<String, String> java = Arrays.stream(ErrorDetailValue.values())
                .collect(Collectors.toMap(ErrorDetailValue::wire, ErrorDetailValue::key));
        assertThat(java).isEqualTo(node);
    }

    @Test
    void statusesAreHttpErrorStatuses() {
        assertThat(ErrorCode.values()).allSatisfy(c -> assertThat(c.status()).isBetween(400, 599));
        assertThat(ErrorCode.DUPLICATE_ENTRY.status()).isEqualTo(409);
        assertThat(ErrorCode.OCR_UNREADABLE.status()).isEqualTo(422);
    }
}
