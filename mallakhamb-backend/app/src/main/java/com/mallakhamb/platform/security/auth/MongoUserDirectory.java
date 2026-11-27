package com.mallakhamb.platform.security.auth;

import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import java.util.Locale;
import java.util.Map;
import org.bson.types.ObjectId;
import org.jspecify.annotations.Nullable;

/**
 * The accounts as Node's repositories hold them (user-repository-resolver.js): player is {@code players}, coach is
 * {@code coaches}, admin and superadmin are {@code admins} (a Super Admin is an Admin document), judge is
 * {@code judges} (JudgeAccount). {@code findById} casts the id as Mongoose does: no id finds nothing, an id that is not
 * an ObjectId is a CastError (thrown: the middleware's 500). The identity module replaces this with its stores.
 */
public final class MongoUserDirectory implements UserDirectory {

    private final MongoDatabase db;

    public MongoUserDirectory(MongoDatabase db) {
        this.db = db;
    }

    @Override
    public @Nullable Map<String, Object> findById(@Nullable Object userType, @Nullable Object userId) {
        if (!(userType instanceof String type)) {
            throw new IllegalArgumentException("userType.toLowerCase is not a function");
        }
        String collection = switch (type.toLowerCase(Locale.ROOT)) {
            case "player" -> "players";
            case "coach" -> "coaches";
            case "admin", "superadmin" -> "admins";
            case "judge" -> "judges";
            default -> throw new IllegalArgumentException("Invalid user type: " + type);
        };
        if (userId == null) {
            return null;
        }
        if (!(userId instanceof String id) || id.length() != 24 || !ObjectId.isValid(id)) {
            throw new IllegalArgumentException("Cast to ObjectId failed for value at path _id");
        }
        return db.getCollection(collection)
                .find(Filters.eq("_id", new ObjectId(id)))
                .first();
    }
}
