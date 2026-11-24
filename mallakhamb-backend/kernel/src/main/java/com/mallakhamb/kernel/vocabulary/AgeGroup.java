package com.mallakhamb.kernel.vocabulary;

import com.mallakhamb.kernel.wire.UnknownWireValueException;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An age group as stored and sent: one of the COP brackets, {@code AllAges} (a category value only), or a
 * competition's own custom key ({@code Custom…}). A value type, not an enum, because custom keys are data (decision
 * E1, finding F7).
 *
 * <p>Node: {@code config/cop-rules.js} {@code AGE_GROUPS}, {@code ALL_AGES}, {@code CUSTOM_KEY_SOURCE},
 * {@code AGE_GROUP_PATTERN}, {@code CATEGORY_AGE_GROUP_PATTERN}. {@code AgeGroupNodeParityTest} checks these against
 * Node's values. Ranges, labels and order are COP and competition data; they live in the engines.
 */
public record AgeGroup(String wire) {

    public static final AgeGroup UNDER_10 = new AgeGroup("Under10");
    public static final AgeGroup UNDER_12 = new AgeGroup("Under12");
    public static final AgeGroup UNDER_14 = new AgeGroup("Under14");
    public static final AgeGroup UNDER_16 = new AgeGroup("Under16");
    public static final AgeGroup UNDER_18 = new AgeGroup("Under18");
    public static final AgeGroup ABOVE_16 = new AgeGroup("Above16");
    public static final AgeGroup ABOVE_18 = new AgeGroup("Above18");
    public static final AgeGroup ALL_AGES = new AgeGroup("AllAges");

    /** The COP brackets, in Node's order. */
    public static final List<AgeGroup> COP_BRACKETS =
            List.of(UNDER_10, UNDER_12, UNDER_14, UNDER_16, UNDER_18, ABOVE_16, ABOVE_18);

    /** Node's {@code CUSTOM_KEY_SOURCE}. */
    static final String CUSTOM_KEY_SOURCE = "Custom[A-Za-z0-9]{1,40}";

    private static final Pattern CUSTOM = Pattern.compile(CUSTOM_KEY_SOURCE);
    private static final Pattern ENTRY = Pattern.compile("(?:" + bracketAlternation() + "|" + CUSTOM_KEY_SOURCE + ")");
    private static final Pattern CATEGORY =
            Pattern.compile("(?:" + bracketAlternation() + "|" + ALL_AGES.wire + "|" + CUSTOM_KEY_SOURCE + ")");

    public AgeGroup {
        Objects.requireNonNull(wire, "wire");
    }

    /**
     * An age group an athlete, a team or an entry may carry (Node's {@code AGE_GROUP_PATTERN}): a COP bracket or a
     * custom key, never {@code AllAges}.
     */
    public static AgeGroup entry(String value) {
        if (value == null || !ENTRY.matcher(value).matches()) {
            throw new UnknownWireValueException("AgeGroup", value);
        }
        return new AgeGroup(value);
    }

    /**
     * An age group a category (panel, score sheet, running order, draw) may carry (Node's {@code
     * CATEGORY_AGE_GROUP_PATTERN}): a COP bracket, {@code AllAges} or a custom key.
     */
    public static AgeGroup category(String value) {
        if (value == null || !CATEGORY.matcher(value).matches()) {
            throw new UnknownWireValueException("AgeGroup", value);
        }
        return new AgeGroup(value);
    }

    /** Node's {@code isCustomAgeGroup}. */
    public boolean isCustom() {
        return CUSTOM.matcher(wire).matches();
    }

    public boolean isAllAges() {
        return ALL_AGES.wire.equals(wire);
    }

    public boolean isCopBracket() {
        return COP_BRACKETS.contains(this);
    }

    /** The JS source of the entry pattern, for the parity test. */
    static String entryPatternSource() {
        return "^" + ENTRY.pattern() + "$";
    }

    /** The JS source of the category pattern, for the parity test. */
    static String categoryPatternSource() {
        return "^" + CATEGORY.pattern() + "$";
    }

    private static String bracketAlternation() {
        return String.join("|", COP_BRACKETS.stream().map(AgeGroup::wire).toList());
    }

    @Override
    public String toString() {
        return wire;
    }
}
