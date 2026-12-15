package com.mallakhamb.platform.error;

/** Node's {@code AuthorizationError}: {@link ErrorCode#AUTHORIZATION_ERROR} unless the throw site names another code. */
public class AuthorizationException extends ApiException {

    private static final long serialVersionUID = 1L;

    public AuthorizationException(MessageKey key, Object... args) {
        super(ErrorCode.AUTHORIZATION_ERROR, key, args);
    }

    public AuthorizationException(ErrorCode code, MessageKey key, Object... args) {
        super(code, key, args);
    }
}
