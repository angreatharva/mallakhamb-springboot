package com.mallakhamb.platform.error;

/** Node's {@code AuthenticationError}: {@link ErrorCode#AUTHENTICATION_ERROR} unless the throw site names another code. */
public class AuthenticationException extends ApiException {

    private static final long serialVersionUID = 1L;

    public AuthenticationException(MessageKey key, Object... args) {
        super(ErrorCode.AUTHENTICATION_ERROR, key, args);
    }

    public AuthenticationException(ErrorCode code, MessageKey key, Object... args) {
        super(code, key, args);
    }
}
