package com.mallakhamb.platform.web.validation;

import static com.mallakhamb.platform.web.validation.BodyChain.body;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mallakhamb.platform.error.ApiException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BodyChainWildcardTest {

    @Test
    void anUnclosedBracketInABodyKeyIsAValidationErrorNotA500() {
        Map<String, Object> rows = new LinkedHashMap<>();
        rows.put("x[", 1);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("rows", rows);
        assertThatThrownBy(() -> BodyChain.validate(
                        params,
                        body("rows").isArray(0, 120).withMessage("rows must be a list of at most 120 players"),
                        body("rows.*._id").optional(BodyChain.Optional.NULLABLE).matches(v -> v.length() == 24)))
                .isInstanceOf(ApiException.class);
    }
}
