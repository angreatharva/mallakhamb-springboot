package com.mallakhamb.platform.mongo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every index the Mongoose schemas declare, by model (generated: {@code npm run gen:indexes} →
 * {@code mongo/index-catalog.json}). Key order and options are as Node's index-manager passes them to createIndex.
 */
public record IndexCatalog(List<ModelIndexes> models) {

    public record ModelIndexes(String model, String collection, List<Declared> indexes) {}

    /** One {@code schema.indexes()} entry: the ordered key and Mongoose's options ({@code name} included if set). */
    public record Declared(Document key, Document options) {}

    public static IndexCatalog load() {
        try (InputStream in = IndexCatalog.class.getResourceAsStream("/mongo/index-catalog.json")) {
            if (in == null) {
                throw new IllegalStateException("mongo/index-catalog.json missing (npm run gen:indexes)");
            }
            JsonNode root = JsonMapper.builder().build().readTree(in);
            List<ModelIndexes> models = new ArrayList<>();
            for (JsonNode m : root.get("models")) {
                List<Declared> indexes = new ArrayList<>();
                for (JsonNode i : m.get("indexes")) {
                    Document key = new Document();
                    for (JsonNode pair : i.get("key")) {
                        key.append(pair.get(0).asString(), pair.get(1).asInt());
                    }
                    indexes.add(new Declared(key, toDocument(i.get("options"))));
                }
                models.add(new ModelIndexes(
                        m.get("model").asString(), m.get("collection").asString(), List.copyOf(indexes)));
            }
            return new IndexCatalog(List.copyOf(models));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Document toDocument(JsonNode node) {
        Document out = new Document();
        for (Map.Entry<String, JsonNode> e : node.properties()) {
            out.append(e.getKey(), value(e.getValue()));
        }
        return out;
    }

    private static Object value(JsonNode v) {
        if (v.isObject()) {
            return toDocument(v);
        }
        if (v.isArray()) {
            List<Object> list = new ArrayList<>();
            v.forEach(x -> list.add(value(x)));
            return list;
        }
        if (v.isBoolean()) {
            return v.asBoolean();
        }
        if (v.isInt()) {
            return v.asInt();
        }
        if (v.isNumber()) {
            return v.asDouble();
        }
        if (v.isNull()) {
            throw new IllegalStateException("index-catalog.json: null option value");
        }
        return v.asString();
    }
}
