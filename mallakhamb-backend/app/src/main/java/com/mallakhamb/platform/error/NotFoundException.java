package com.mallakhamb.platform.error;

/** Node's {@code NotFoundError}: {@link ErrorCode#NOT_FOUND} unless the throw site names another code. */
public class NotFoundException extends ApiException {

    private static final long serialVersionUID = 1L;

    public NotFoundException(MessageKey key, Object... args) {
        super(ErrorCode.NOT_FOUND, key, args);
    }

    public NotFoundException(ErrorCode code, MessageKey key, Object... args) {
        super(code, key, args);
    }
}
