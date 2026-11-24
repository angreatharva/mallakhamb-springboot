package com.mallakhamb.kernel.id;

import java.util.Locale;
import java.util.regex.Pattern;

/** Validation shared by the typed ids. Ids are 24 hex characters, normalised to lower case like {@code ObjectId}. */
public final class EntityIds {

    private static final Pattern HEX24 = Pattern.compile("[0-9a-fA-F]{24}");

    private EntityIds() {}

    /** True if {@code value} is a 24-character hex id. */
    public static boolean isValid(String value) {
        return value != null && HEX24.matcher(value).matches();
    }

    /** The lower-case form of a 24-hex id; throws {@link InvalidEntityIdException} otherwise. */
    public static String normalise(String type, String value) {
        if (!isValid(value)) {
            throw new InvalidEntityIdException(type, value);
        }
        return value.toLowerCase(Locale.ROOT);
    }
}
