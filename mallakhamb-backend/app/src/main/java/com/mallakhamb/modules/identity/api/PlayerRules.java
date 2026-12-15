package com.mallakhamb.modules.identity.api;

import static com.mallakhamb.platform.web.validation.BodyChain.body;

import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.error.MessageTexts;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.web.validation.BodyChain;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * player.validator.js createPlayer's chains that the coach's sign-up shares ({@code COACH_REGISTER_FIELDS}), kept in
 * one place so the two paths cannot drift.
 */
public final class PlayerRules {

    /** cop-rules.js GENDERS. */
    public static final List<String> GENDERS = List.of("Male", "Female");

    private PlayerRules() {}

    /** {@code new Date(value).getTime()} for a body value: NaN where JS (or Java's JsDate) cannot read it. */
    public static double jsTime(@Nullable Object value) {
        if (value instanceof Double d) {
            return d;
        }
        if (value instanceof java.util.Date d) {
            return d.getTime();
        }
        if (value instanceof String str) {
            try {
                return com.mallakhamb.kernel.time.JsDate.parse(str, java.time.ZoneId.systemDefault());
            } catch (com.mallakhamb.kernel.time.JsDate.UnsupportedDateFormatException e) {
                return Double.NaN; // V8's legacy formats: K70
            }
        }
        return value == null ? 0 : Double.NaN; // new Date(null) is the epoch
    }

    /** player.validator.js ageOn(dateOfBirth, now): whole years, by UTC fields. */
    public static int ageOn(double born, Clock clock) {
        ZonedDateTime b = Instant.ofEpochMilli((long) born).atZone(ZoneOffset.UTC);
        ZonedDateTime n = Instant.ofEpochMilli(clock.millis()).atZone(ZoneOffset.UTC);
        int age = n.getYear() - b.getYear();
        boolean beforeBirthday = n.getMonthValue() < b.getMonthValue()
                || (n.getMonthValue() == b.getMonthValue() && n.getDayOfMonth() < b.getDayOfMonth());
        return beforeBirthday ? age - 1 : age;
    }

    public static BodyChain firstName() {
        return body("firstName")
                .trim()
                .notEmpty()
                .withMessage(MessageKey.FIRST_NAME_IS_REQUIRED)
                .isLength(2, 50)
                .withMessage(MessageKey.FIRST_NAME_MUST_BE_BETWEEN_2_AND)
                .escape();
    }

    public static BodyChain lastName() {
        return body("lastName")
                .trim()
                .notEmpty()
                .withMessage(MessageKey.LAST_NAME_IS_REQUIRED)
                .isLength(2, 50)
                .withMessage(MessageKey.LAST_NAME_MUST_BE_BETWEEN_2_AND)
                .escape();
    }

    public static BodyChain guardianConsent(Clock clock) {
        return body("guardianConsent").customWithBody((value, b) -> {
            Object born = b.get("dateOfBirth");
            double t = jsTime(born);
            if (!JsValues.truthy(born) || Double.isNaN(t)) {
                return true; // reported by dateOfBirth
            }
            if (ageOn(t, clock) < 18 && !(Boolean.TRUE.equals(value) || "true".equals(value))) {
                throw new BodyChain.JsError("A parent or guardian must consent to registering a player under 18");
            }
            return true;
        });
    }

    public static BodyChain dateOfBirth(Clock clock) {
        return body("dateOfBirth")
                .trim()
                .notEmpty()
                .withMessage(MessageKey.DATE_OF_BIRTH_IS_REQUIRED)
                .isISO8601()
                .withMessage(MessageKey.DATE_OF_BIRTH_MUST_BE_A_VALID)
                .toDate()
                .custom(value -> {
                    double years = (clock.millis() - jsTime(value)) / (365.25 * 24 * 60 * 60 * 1000);
                    int age = (int) Math.floor(years);
                    if (age < 5 || age > 100) {
                        throw new BodyChain.JsError("Age must be between 5 and 100 years");
                    }
                    return true;
                });
    }

    public static BodyChain gender() {
        return body("gender")
                .trim()
                .notEmpty()
                .withMessage("gender is required")
                .isIn(GENDERS)
                .withMessage(MessageTexts.format(MessageKey.GENDER_MUST_BE_ONE_OF, String.join(", ", GENDERS)));
    }
}
