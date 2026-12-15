package com.mallakhamb.engines.js;

/** A plain JS {@code Error} thrown by Node's engine code (not a ValidationError): the message is checked word for word. */
public class JsError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JsError(String message) {
        super(message);
    }
}
