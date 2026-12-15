package com.mallakhamb.kernel.wire;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Lookup helpers shared by every generated {@link WireEnum}. */
public final class WireEnums {

    private WireEnums() {}

    /** An index from wire value to constant. Fails at class initialisation if two constants share a wire value. */
    public static <E extends Enum<E> & WireEnum> Map<String, E> index(E[] values) {
        Map<String, E> byWire = new LinkedHashMap<>();
        for (E value : values) {
            E previous = byWire.put(value.wire(), value);
            if (previous != null) {
                throw new IllegalStateException("Duplicate wire value '" + value.wire() + "' in "
                        + value.getDeclaringClass().getSimpleName());
            }
        }
        return Collections.unmodifiableMap(byWire);
    }

    /** The constant for an exact wire value (case-sensitive, as Mongoose enums are). */
    public static <E extends Enum<E> & WireEnum> E parse(Map<String, E> byWire, String value, Class<E> type) {
        E found = value == null ? null : byWire.get(value);
        if (found == null) {
            throw new UnknownWireValueException(type.getSimpleName(), value);
        }
        return found;
    }

    /** The constant for a wire value that must also belong to a named subset (a field that accepts fewer values). */
    public static <E extends Enum<E> & WireEnum> E parseIn(
            Map<String, E> byWire, String value, Class<E> type, Set<E> allowed) {
        E found = parse(byWire, value, type);
        if (!allowed.contains(found)) {
            throw new UnknownWireValueException(type.getSimpleName(), value);
        }
        return found;
    }

    /** The wire values of some constants, in iteration order. */
    public static java.util.List<String> wires(Collection<? extends WireEnum> values) {
        return values.stream().map(WireEnum::wire).toList();
    }
}
