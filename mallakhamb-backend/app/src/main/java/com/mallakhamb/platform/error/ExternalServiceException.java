package com.mallakhamb.platform.error;

/** Node's {@code ExternalServiceError (EXTERNAL_SERVICE_ERROR)}: {@link ErrorCode#EXTERNAL_SERVICE_ERROR} unless the throw site names another code. */
public class ExternalServiceException extends ApiException {

    private static final long serialVersionUID = 1L;

    public ExternalServiceException(MessageKey key, Object... args) {
        super(ErrorCode.EXTERNAL_SERVICE_ERROR, key, args);
    }

    public ExternalServiceException(ErrorCode code, MessageKey key, Object... args) {
        super(code, key, args);
    }
}
