package com.mallakhamb.kernel.wire;

/**
 * A wire value that no constant (or no allowed subset) of a vocabulary type accepts. The kernel has no platform
 * dependency, so this is a plain {@link IllegalArgumentException}; the platform's exception handler turns it into
 * Node's validation error.
 */
public final class UnknownWireValueException extends IllegalArgumentException {

    private final String type;
    private final String value;

    public UnknownWireValueException(String type, String value) {
        super("Invalid " + type + ": " + value);
        this.type = type;
        this.value = value;
    }

    /** The vocabulary type's simple name, for example {@code Gender}. */
    public String type() {
        return type;
    }

    /** The rejected value as received; may be {@code null}. */
    public String value() {
        return value;
    }
}
