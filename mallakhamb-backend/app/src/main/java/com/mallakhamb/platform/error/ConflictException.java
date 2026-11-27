package com.mallakhamb.platform.error;

/** Node's {@code ConflictError}: {@link ErrorCode#CONFLICT} unless the throw site names another code. */
public class ConflictException extends ApiException {

    private static final long serialVersionUID = 1L;

    public ConflictException(MessageKey key, Object... args) {
        super(ErrorCode.CONFLICT, key, args);
    }

    public ConflictException(ErrorCode code, MessageKey key, Object... args) {
        super(code, key, args);
    }
}
