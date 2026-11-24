package com.mallakhamb.kernel;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/** Reads {@code node-vocabulary.tsv}: Node's vocabulary as gen-kernel read it from the reference. */
public final class NodeVocabulary {

    private NodeVocabulary() {}

    /** Every row of a given kind, without the kind column. */
    public static List<List<String>> rows(String kind) {
        return all().stream()
                .filter(r -> r.getFirst().equals(kind))
                .map(r -> r.subList(1, r.size()))
                .toList();
    }

    /** The single row of a given kind, without the kind column. */
    public static List<String> row(String kind) {
        List<List<String>> found = rows(kind);
        if (found.size() != 1) {
            throw new IllegalStateException(kind + ": expected one row, found " + found.size());
        }
        return found.getFirst();
    }

    private static List<List<String>> all() {
        try (InputStream in = NodeVocabulary.class.getResourceAsStream("/node-vocabulary.tsv")) {
            if (in == null) {
                throw new IllegalStateException("node-vocabulary.tsv missing: run `npm run gen:kernel` in tools/node");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .map(l -> Arrays.asList(l.split("\t", -1)))
                    .toList();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
