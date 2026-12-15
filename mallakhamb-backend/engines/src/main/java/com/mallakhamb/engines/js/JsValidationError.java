package com.mallakhamb.engines.js;

/**
 * Node's {@code ValidationError} thrown by an engine: the message is the wire text (the module maps it to 400
 * VALIDATION_ERROR), and the golden vectors check it word for word.
 */
public class JsValidationError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JsValidationError(String message) {
        super(message);
    }
}
