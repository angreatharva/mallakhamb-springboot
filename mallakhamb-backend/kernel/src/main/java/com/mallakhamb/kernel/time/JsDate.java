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

    /** V8's non-ISO legacy formats (slashes, M/D/Y, month names, unsigned 6-digit years): refused, never guessed. */
    public static final class UnsupportedDateFormatException extends IllegalArgumentException {
        public UnsupportedDateFormatException(String value) {
            super("Date format not supported (only ISO-shaped dates are): " + value);
        }
    }

    private static final java.util.regex.Pattern ISO_SHAPED =
            java.util.regex.Pattern.compile("\\s*([+-]\\d{6}|\\d{4})(?:-(\\d{1,2})(?:-(\\d{1,2}))?)?"
                    + "(?:[Tt ](\\d{1,2}):(\\d{1,2})(?::(\\d{1,2})(?:([.,])(\\d+))?)?)?"
                    + "\\s*([Zz]|[+-]\\d{2}:\\d{2})?\\s*");

    /**
     * {@code new Date(s).getTime()} for ISO-shaped strings, as V8 computes it: NaN for an invalid field (month 0 or
     * 13, day 0, minute or second 60, a comma before the fraction, 24:00 with anything after it), a day past the
     * month's end rolled into the next month ({@code 2014-04-31} is 1 May), the fraction truncated to milliseconds, a
     * date alone read as UTC and a date-time without an offset read in {@code localZone} (MIGRATION-STATUS O4).
     * Pinned by the {@code jsnumber/dateParse} golden vectors.
     *
     * @throws UnsupportedDateFormatException for any other non-blank string (V8's legacy formats)
     */
    public static double parse(String s, java.time.ZoneId localZone) {
        if (s == null || s.isBlank()) {
            return Double.NaN;
        }
        java.util.regex.Matcher m = ISO_SHAPED.matcher(s);
        if (!m.matches() || m.group(1).equals("-000000")) {
            throw new UnsupportedDateFormatException(s);
        }
        int year = Integer.parseInt(m.group(1).startsWith("+") ? m.group(1).substring(1) : m.group(1));
        int month = m.group(2) == null ? 1 : Integer.parseInt(m.group(2));
        int day = m.group(3) == null ? 1 : Integer.parseInt(m.group(3));
        boolean hasTime = m.group(4) != null;
        int hour = hasTime ? Integer.parseInt(m.group(4)) : 0;
        int minute = hasTime ? Integer.parseInt(m.group(5)) : 0;
        int second = m.group(6) == null ? 0 : Integer.parseInt(m.group(6));
        if (",".equals(m.group(7))) {
            return Double.NaN;
        }
        String fraction = m.group(8) == null ? "0" : (m.group(8) + "00").substring(0, 3);
        int millis = Integer.parseInt(fraction);
        if (month < 1 || month > 12 || day < 1 || day > 31 || minute > 59 || second > 59 || hour > 24) {
            return Double.NaN;
        }
        if (hour == 24 && (minute != 0 || second != 0 || millis != 0)) {
            return Double.NaN;
        }
        LocalDateTime local = java.time.LocalDate.of(year, month, 1)
                .plusDays(day - 1L) // V8's MakeDay: a day past the month's end rolls over
                .atStartOfDay()
                .plusHours(hour)
                .plusMinutes(minute)
                .plusSeconds(second)
                .plusNanos(millis * 1_000_000L);
        String offset = m.group(9);
        long epochMillis;
        if (offset != null) {
            java.time.ZoneOffset zone = offset.equalsIgnoreCase("z") ? ZoneOffset.UTC : ZoneOffset.of(offset);
            epochMillis = local.toInstant(zone).toEpochMilli();
        } else if (!hasTime) {
            epochMillis = local.toInstant(ZoneOffset.UTC).toEpochMilli();
        } else {
            epochMillis = local.atZone(localZone).toInstant().toEpochMilli();
        }
        return epochMillis < -MAX_MS || epochMillis > MAX_MS ? Double.NaN : epochMillis;
    }
}
