package com.mallakhamb.platform.error;

/** Node's {@code ValidationError}: {@link ErrorCode#VALIDATION_ERROR} unless the throw site names another code. */
public class ValidationException extends ApiException {

    private static final long serialVersionUID = 1L;

    public ValidationException(MessageKey key, Object... args) {
        super(ErrorCode.VALIDATION_ERROR, key, args);
    }

    public ValidationException(ErrorCode code, MessageKey key, Object... args) {
        super(code, key, args);
    }
}
