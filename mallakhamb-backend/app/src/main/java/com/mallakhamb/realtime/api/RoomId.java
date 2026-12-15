package com.mallakhamb.realtime.api;

import java.util.Objects;

/** A Socket.IO room. Only {@link Rooms} creates one, so every room id has exactly Node's spelling (03 §4). */
public final class RoomId {

    private final String value;

    RoomId(String value) {
        this.value = Objects.requireNonNull(value, "value");
    }

    public String value() {
        return value;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof RoomId other && other.value.equals(value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return value;
    }
}
