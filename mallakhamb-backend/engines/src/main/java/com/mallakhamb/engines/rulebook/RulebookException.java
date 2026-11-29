package com.mallakhamb.engines.rulebook;

/** A rulebook that cannot be read, or that its semantic checks refuse: the registry does not start with it. */
public class RulebookException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public RulebookException(String message) {
        super(message);
    }
}
