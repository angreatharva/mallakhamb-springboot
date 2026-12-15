package com.mallakhamb.kernel.value;

import com.mallakhamb.kernel.number.JsNumber;

/**
 * A page of a list, with Node's defaults and caps (utils/data/pagination.util): {@code parseInt} of the raw query
 * values (no radix: hex accepted); a missing, zero or non-numeric value falls back (page 1, limit 20); page at least 1; limit 1 to 100.
 */
public record PageQuery(long page, int limit) {

    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;

    /** Keeps a huge parsed value inside {@code long} range before the cast (the caps then apply). */
    private static final double CLAMP = 0x1p62; // the double (Long.MAX_VALUE / 2) rounds to

    public PageQuery {
        if (page < 1 || limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("page " + page + ", limit " + limit);
        }
    }

    /** From the raw query values ({@code null} when absent), as Node's paginate and getPaginationMeta read them. */
    public static PageQuery of(String page, String limit) {
        long p = Math.max(1, orDefault(page, 1));
        int l = (int) Math.min(Math.max(1, orDefault(limit, DEFAULT_LIMIT)), MAX_LIMIT);
        return new PageQuery(p, l);
    }

    /** {@code parseInt(value) || fallback}: NaN and 0 (also -0) fall back. */
    private static long orDefault(String value, long fallback) {
        double parsed = JsNumber.parseInt(value); // no radix, as Node calls it: "0x10" is 16 (finding F28)
        if (Double.isNaN(parsed) || parsed == 0) {
            return fallback;
        }
        return (long) Math.max(Math.min(parsed, CLAMP), -CLAMP);
    }

    /** How many documents to skip. */
    public long offset() {
        return (page - 1) * limit;
    }

    /** Node's getPaginationMeta. */
    public Meta meta(long total) {
        long totalPages = (total + limit - 1) / limit;
        return new Meta(page, limit, total, totalPages, page < totalPages, page > 1);
    }

    /** The pagination block Node sends, field for field. */
    public record Meta(
            long currentPage,
            int itemsPerPage,
            long totalItems,
            long totalPages,
            boolean hasNextPage,
            boolean hasPrevPage) {}
}
