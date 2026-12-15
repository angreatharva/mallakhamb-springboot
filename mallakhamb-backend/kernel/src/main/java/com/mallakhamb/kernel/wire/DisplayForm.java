package com.mallakhamb.kernel.wire;

import java.util.Objects;

/**
 * A vocabulary value that one collection stores in its display form rather than its wire form ({@code
 * scores.competitionType} holds {@code Competition I}, not {@code competition_1}: 08 §4). Java code works with the
 * value; the Mongo converter for this wrapper writes and reads the display form.
 */
public record DisplayForm<T extends WireEnum>(T value) {

    public DisplayForm {
        Objects.requireNonNull(value, "value");
    }
}
