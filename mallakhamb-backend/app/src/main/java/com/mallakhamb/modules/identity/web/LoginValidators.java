package com.mallakhamb.modules.identity.web;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.validation.BodyChain;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** The login validators, as the routes declare them (express-validator chains; see {@link BodyChain}). */
final class LoginValidators {

    private LoginValidators() {}

    /** player-login-id.util.js LOGIN_ID_PATTERN. */
    private static final Pattern LOGIN_ID_PATTERN = Pattern.compile("^[a-z0-9]+(\\.[a-z0-9]+){1,3}$");

    /** coach.routes.js loginValidation. */
    static BodyChain[] coach() {
        return new BodyChain[] {
            body("email").isEmail().withMessage(MessageKey.VALID_EMAIL_IS_REQUIRED),
            body("password").notEmpty().withMessage(MessageKey.PASSWORD_IS_REQUIRED)
        };
    }

    /** player.routes.js loginValidation: common.validator.js accountIdentifier(), then the password, trimmed. */
    static BodyChain[] player() {
        return new BodyChain[] {
            accountIdentifier(), body("password").trim().notEmpty().withMessage(MessageKey.PASSWORD_IS_REQUIRED)
        };
    }

    /**
     * common.validator.js {@code accountIdentifier()}: {@code identifier} (else the old {@code email}), trimmed and
     * lower-cased, an email or a Player ID. Also the reset screens' rule (I6c).
     */
    static BodyChain accountIdentifier() {
        return body("identifier")
                .customSanitizer((value, req) -> {
                    Object raw = value == null || value == BodyChain.UNDEFINED
                            ? (req.containsKey("email") ? req.get("email") : BodyChain.UNDEFINED)
                            : value;
                    return raw instanceof String s ? JsStrings.trim(s).toLowerCase(Locale.ROOT) : raw;
                })
                .notEmpty()
                .withMessage(MessageKey.EMAIL_OR_PLAYER_ID_IS_REQUIRED)
                .isString()
                .withMessage(MessageKey.EMAIL_OR_PLAYER_ID_MUST_BE_TEXT)
                .isLength(0, 254)
                .withMessage(MessageKey.EMAIL_OR_PLAYER_ID_IS_TOO_LONG)
                .custom(LoginValidators::identifierShape);
    }

    /**
     * judge.validator.js login: the identifier is whichever of {@code email}/{@code username} was sent
     * ({@code String(value || req.body.username || '').trim()}); the password trimmed.
     */
    static BodyChain[] judge() {
        return new BodyChain[] {
            body("email").customWithBody((value, req) -> {
                Object raw = JsValues.truthy(value == BodyChain.UNDEFINED ? null : value) ? value : req.get("username");
                String identifier = JsStrings.trim(JsValues.truthy(raw) ? JsValues.string(raw) : "");
                if (identifier.isEmpty()) {
                    throw new BodyChain.JsError(
                            com.mallakhamb.platform.error.MessageTexts.format(MessageKey.EMAIL_IS_REQUIRED));
                }
                if (!looseEmail(identifier)) {
                    throw new BodyChain.JsError(com.mallakhamb.platform.error.MessageTexts.format(
                            MessageKey.PLEASE_PROVIDE_A_VALID_EMAIL_ADDRESS));
                }
                return true;
            }),
            body("password").trim().notEmpty().withMessage(MessageKey.PASSWORD_IS_REQUIRED)
        };
    }

    /**
     * accountIdentifier's custom check, with the TypeErrors V8 throws when the value is not a string or an array
     * ({@code value.includes(...)}).
     */
    private static boolean identifierShape(@org.jspecify.annotations.Nullable Object value) {
        boolean hasAt;
        if (value instanceof String s) {
            hasAt = s.contains("@");
        } else if (value instanceof List<?> l) {
            hasAt = l.contains("@");
        } else if (value == null || value == BodyChain.UNDEFINED) {
            throw new BodyChain.JsError(
                    "Cannot read properties of " + (value == null ? "null" : "undefined") + " (reading 'includes')");
        } else {
            throw new BodyChain.JsError("value.includes is not a function");
        }
        String text = JsValues.string(value);
        if (hasAt) {
            // Loose on purpose: /^\S+@\S+\.\S+$/
            if (!looseEmail(text)) {
                throw new BodyChain.JsError("Please provide a valid email address");
            }
        } else if (!LOGIN_ID_PATTERN.matcher(text).matches()) {
            throw new BodyChain.JsError("Player ID looks like firstname.lastname.ddmmyy");
        }
        return true;
    }

    /** {@code /^\S+@\S+\.\S+$/} with JS's whitespace: no space, an '@' after the first character, a '.' after that. */
    static boolean looseEmail(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (JsStrings.isSpace(s.charAt(i))) {
                return false;
            }
        }
        int at = s.indexOf('@', 1);
        int dot = s.lastIndexOf('.', s.length() - 2);
        return at >= 1 && dot >= at + 2;
    }
}
