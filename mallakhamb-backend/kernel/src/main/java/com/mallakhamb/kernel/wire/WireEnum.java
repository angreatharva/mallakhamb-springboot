package com.mallakhamb.kernel.wire;

/**
 * An enum whose values are stored in MongoDB and sent over the API. The Java constant name is clean; {@link #wire()}
 * is exactly the value Node stores and sends. The platform serialises every {@code WireEnum} by {@code wire()}, so no
 * enum needs an annotation (08 §3).
 */
public interface WireEnum {

    /** The value as Node stores and sends it, byte for byte. */
    String wire();
}
