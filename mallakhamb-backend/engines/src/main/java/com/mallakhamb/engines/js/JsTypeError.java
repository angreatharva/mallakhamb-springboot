package com.mallakhamb.engines.js;

/** JS {@code TypeError}, where Node's engine code throws one (a property read on null); the message is V8's. */
public class JsTypeError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public JsTypeError(String message) {
        super(message);
    }

    /** V8's {@code Cannot read properties of null (reading 'x')}. */
    public static JsTypeError readOf(@org.jspecify.annotations.Nullable Object nullish, String property) {
        return new JsTypeError("Cannot read properties of " + Js.string(nullish) + " (reading '" + property + "')");
    }
}
