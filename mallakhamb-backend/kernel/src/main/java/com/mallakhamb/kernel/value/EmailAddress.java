package com.mallakhamb.kernel.value;

import com.mallakhamb.kernel.text.JsString;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/** Node's email normalisation (utils/validation/sanitization.util normalizeEmail): JS trim, then lower case. */
public final class EmailAddress {

    private EmailAddress() {}

    /** {@code email.trim().toLowerCase()}; {@code null} stays {@code null}. */
    public static @Nullable String normalize(@Nullable String email) {
        return email == null ? null : JsString.trim(email).toLowerCase(Locale.ROOT);
    }
}
