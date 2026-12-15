package com.mallakhamb.platform.error;

/** Node's {@code BusinessRuleError}: {@link ErrorCode#BUSINESS_RULE_VIOLATION} unless the throw site names another code. */
public class BusinessRuleException extends ApiException {

    private static final long serialVersionUID = 1L;

    public BusinessRuleException(MessageKey key, Object... args) {
        super(ErrorCode.BUSINESS_RULE_VIOLATION, key, args);
    }

    public BusinessRuleException(ErrorCode code, MessageKey key, Object... args) {
        super(code, key, args);
    }
}
