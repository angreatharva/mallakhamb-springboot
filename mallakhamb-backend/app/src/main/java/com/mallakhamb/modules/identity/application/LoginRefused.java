package com.mallakhamb.modules.identity.application;

import com.mallakhamb.platform.error.ApiException;
import com.mallakhamb.platform.error.ErrorCode;
import java.util.Map;

/**
 * A refusal whose text Node builds at the throw site, so it is not a catalogue entry: {@code new
 * AuthenticationError(lockoutMessage(minutes))} and {@code new NotFoundError('Super admin account')} (NotFoundError's
 * {@code `${resource} not found`}).
 */
public final class LoginRefused extends ApiException {

    private static final long serialVersionUID = 1L;

    private LoginRefused(ErrorCode code, String message) {
        super(code, message, Map.of());
    }

    /** {@code new AuthenticationError(message)}. */
    public static LoginRefused authentication(String message) {
        return new LoginRefused(ErrorCode.AUTHENTICATION_ERROR, message);
    }

    /** {@code new NotFoundError(resource)}. */
    public static LoginRefused notFound(String resource) {
        return new LoginRefused(ErrorCode.NOT_FOUND, resource + " not found");
    }
}
