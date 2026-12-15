package com.mallakhamb.kernel.id;

/** A string that isn't a valid id for a typed id. The platform maps it to Node's invalid-id error. */
public final class InvalidEntityIdException extends IllegalArgumentException {

    private final String type;

    public InvalidEntityIdException(String type, String value) {
        super("Invalid " + type + ": " + value);
        this.type = type;
    }

    /** The typed id's simple name, for example {@code TeamId}. */
    public String type() {
        return type;
    }
}
