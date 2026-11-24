package com.mallakhamb.kernel.time;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** JavaScript Date semantics the wire depends on. Pinned by the {@code jsnumber/dateToJson} golden vectors. */
public final class JsDate {

    /** The range of a JS Date: ±8.64e15 ms from the epoch. */
    public static final long MAX_MS = 8_640_000_000_000_000L;

    private JsDate() {}

    /**
     * {@code Date#toJSON} ({@code toISOString}): UTC, always three millisecond digits, a four-digit year for 0000 to
     * 9999, otherwise a sign and six digits ({@code +275760-09-13T00:00:00.000Z}).
     */
    public static String toJson(long epochMillis) {
        if (epochMillis < -MAX_MS || epochMillis > MAX_MS) {
            throw new IllegalArgumentException("outside the JS Date range: " + epochMillis);
        }
        LocalDateTime t = LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMillis), ZoneOffset.UTC);
        int year = t.getYear();
        String y = year >= 0 && year <= 9999
                ? String.format("%04d", year)
                : (year < 0 ? "-" : "+") + String.format("%06d", Math.abs(year));
        return String.format(
                "%s-%02d-%02dT%02d:%02d:%02d.%03dZ",
                y,
                t.getMonthValue(),
                t.getDayOfMonth(),
                t.getHour(),
                t.getMinute(),
                t.getSecond(),
                t.getNano() / 1_000_000);
    }

    /** {@code Date#toJSON} of an instant (millisecond precision, as JS). */
    public static String toJson(Instant instant) {
        return toJson(instant.toEpochMilli());
    }
}
