package com.mallakhamb.platform.web.validation;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.json.JsValues;
import java.util.regex.Pattern;

/** validators/common.validator.js: the rules the routes share, as {@link BodyChain}s. */
public final class CommonRules {

    /** validator.js {@code isHexadecimal}: an optional 0x/0h prefix, then hex digits. */
    private static final Pattern HEX = Pattern.compile("(?i)(0x|0h)?[0-9a-f]+");

    private CommonRules() {}

    /** Mongoose {@code ObjectId.isValid} on a request string, as Node answers it: 24 hexadecimal characters. */
    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{24}");

    public static boolean isObjectId(@org.jspecify.annotations.Nullable Object value) {
        return value instanceof String s && OBJECT_ID.matcher(s).matches();
    }

    /** {@code objectId(field, 'param')}: trimmed, required, an ObjectId ("Invalid <field> format"). */
    public static BodyChain objectId(String field) {
        return body(field).trim().notEmpty().withMessage(field + " is required").custom(v -> {
            if (!isObjectId(v)) {
                throw new BodyChain.JsError("Invalid " + field + " format");
            }
            return true;
        });
    }

    /** validator.js {@code isMongoId}: 24 characters and {@code isHexadecimal}. */
    public static boolean isMongoId(String s) {
        return s.length() == 24 && HEX.matcher(s).matches();
    }

    /** {@code email(field)}: trimmed, required, an email, lower-cased. */
    public static BodyChain email(String field) {
        return body(field)
                .trim()
                .notEmpty()
                .withMessage(MessageKey.EMAIL_IS_REQUIRED)
                .isEmail()
                .withMessage(MessageKey.PLEASE_PROVIDE_A_VALID_EMAIL_ADDRESS)
                .toLowerCase();
    }

    /** {@code phone(field, { isOptional })}: 10 to 15 digits once everything else is dropped. */
    public static BodyChain phone(String field, boolean isOptional) {
        BodyChain chain = isOptional
                ? body(field).optional(BodyChain.Optional.FALSY)
                : body(field).notEmpty().withMessage(MessageKey.PHONE_NUMBER_IS_REQUIRED);
        return chain.trim().custom(value -> {
            // String(value).replace(/\D/g, ''): the trim before it made the value a string
            int digits = 0;
            for (char c : JsValues.string(value).toCharArray()) {
                if (c >= '0' && c <= '9') {
                    digits++;
                }
            }
            if (digits < 10 || digits > 15) {
                throw new BodyChain.JsError("Phone number must contain between 10 and 15 digits");
            }
            return true;
        });
    }

    /** {@code password(field)}: trimmed, required, 8 or more, a lower-case letter, an upper-case letter and a digit. */
    public static BodyChain password(String field) {
        return body(field)
                .trim()
                .notEmpty()
                .withMessage(MessageKey.PASSWORD_IS_REQUIRED)
                .isLength(8, null)
                .withMessage(MessageKey.PASSWORD_MUST_BE_AT_LEAST_8_CHARACTERS)
                .matches(CommonRules::strongPassword)
                .withMessage(MessageKey.PASSWORD_MUST_CONTAIN_AT_LEAST_ONE_UPPERCASE);
    }

    /**
     * {@code /^(?=.*[a-z])(?=.*[A-Z])(?=.*\d)/}: each lookahead scans from the start up to the first JS line terminator
     * ({@code .} stops there), so the three kinds of character must all appear before it.
     */
    public static boolean strongPassword(String s) {
        boolean lower = false;
        boolean upper = false;
        boolean digit = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029') {
                break;
            }
            lower |= c >= 'a' && c <= 'z';
            upper |= c >= 'A' && c <= 'Z';
            digit |= c >= '0' && c <= '9';
        }
        return lower && upper && digit;
    }
}
