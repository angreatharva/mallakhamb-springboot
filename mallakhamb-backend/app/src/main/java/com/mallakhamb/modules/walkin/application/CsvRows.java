package com.mallakhamb.modules.walkin.application;

import java.util.ArrayList;
import java.util.List;

/**
 * The CSV reader behind {@code wb.csv.read} (ExcelJS over fast-csv with its defaults): comma-separated, a field that
 * starts with a double quote runs to the closing quote (a doubled quote inside is one quote, a line break inside
 * stays), a quote in the middle of a bare field is just a character, a blank line is a row of one empty value. A
 * quote that never closes, or text after a closing quote, is an error: Node's promise rejects and the request ends in
 * a 500.
 */
final class CsvRows {

    /** What fast-csv rejects with. */
    static final class ParseError extends RuntimeException {
        private static final long serialVersionUID = 1L;

        ParseError(String message) {
            super(message, null, false, false);
        }
    }

    private CsvRows() {}

    static List<List<String>> parse(String text) {
        List<List<String>> rows = new ArrayList<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            List<String> row = new ArrayList<>();
            while (true) {
                StringBuilder field = new StringBuilder();
                if (i < n && text.charAt(i) == '"') {
                    i++;
                    boolean closed = false;
                    while (i < n) {
                        char c = text.charAt(i);
                        if (c == '"') {
                            if (i + 1 < n && text.charAt(i + 1) == '"') {
                                field.append('"');
                                i += 2;
                                continue;
                            }
                            closed = true;
                            i++;
                            break;
                        }
                        field.append(c);
                        i++;
                    }
                    if (!closed) {
                        throw new ParseError("Parse Error: missing closing quote");
                    }
                    if (i < n && text.charAt(i) != ',' && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                        throw new ParseError("Parse Error: text after the closing quote");
                    }
                } else {
                    while (i < n && text.charAt(i) != ',' && text.charAt(i) != '\n' && text.charAt(i) != '\r') {
                        field.append(text.charAt(i));
                        i++;
                    }
                }
                row.add(field.toString());
                if (i < n && text.charAt(i) == ',') {
                    i++;
                    continue;
                }
                break;
            }
            rows.add(row);
            if (i < n && text.charAt(i) == '\r') {
                i++;
                if (i < n && text.charAt(i) == '\n') {
                    i++;
                }
            } else if (i < n && text.charAt(i) == '\n') {
                i++;
            }
        }
        return rows;
    }
}
