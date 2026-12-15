package com.mallakhamb.platform.mongo;

import com.mongodb.MongoCommandException;
import com.mongodb.client.MongoDatabase;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Mongoose's {@code autoCreate}: when a model is compiled on a connection, its collection is created if it does not
 * exist, with or without {@code autoIndex}. So a fresh database gets every model's collection on Node's first start,
 * a model with no indexes included ({@code sessionrevocations}). No schema passes collection options (capped,
 * collation, timeseries), so this is a plain {@code create}.
 */
public final class MongooseCollections {

    private static final int NAMESPACE_EXISTS = 48;

    private MongooseCollections() {}

    /** Creates the missing collections; returns their names. */
    public static List<String> ensure(MongoDatabase db, IndexCatalog catalog) {
        Set<String> existing = db.listCollectionNames().into(new HashSet<>());
        List<String> created = new ArrayList<>();
        for (IndexCatalog.ModelIndexes model : catalog.models()) {
            if (existing.contains(model.collection())) {
                continue;
            }
            try {
                db.createCollection(model.collection());
                created.add(model.collection());
            } catch (MongoCommandException e) {
                if (e.getErrorCode() != NAMESPACE_EXISTS) { // another instance won the race, as Mongoose ignores
                    throw e;
                }
            }
        }
        return created;
    }
}
