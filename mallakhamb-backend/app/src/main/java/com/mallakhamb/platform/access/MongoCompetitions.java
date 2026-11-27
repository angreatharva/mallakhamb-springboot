package com.mallakhamb.platform.access;

import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import java.util.Map;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;

/**
 * The lock's competition lookup ({@code competitionRepository.findById(id, { select: 'name endDate status' })})
 * over the {@code competitions} collection, casting the id as Mongoose does: an ObjectId, a 24-hex string, or an
 * object's {@code _id}; a number matches nothing here; anything else is a CastError. The competition module may
 * replace this.
 */
public final class MongoCompetitions implements CompetitionLock.Competitions {

    private final MongoDatabase db;

    public MongoCompetitions(MongoDatabase db) {
        this.db = db;
    }

    @Override
    public @Nullable Map<String, Object> findById(Object id) {
        Object value = id instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : id;
        ObjectId oid;
        if (value instanceof ObjectId o) {
            oid = o;
        } else if (value instanceof String s && s.matches("[0-9a-fA-F]{24}")) {
            oid = new ObjectId(s);
        } else if (value instanceof Number) {
            return null;
        } else {
            throw new CompetitionLock.CastError(value);
        }
        return db.getCollection("competitions")
                .find(Filters.eq("_id", oid))
                .projection(Projections.include("name", "endDate", "status"))
                .first();
    }
}
