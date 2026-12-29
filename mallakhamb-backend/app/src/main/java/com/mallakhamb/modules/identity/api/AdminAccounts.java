package com.mallakhamb.modules.identity.api;

import com.mallakhamb.modules.identity.application.RegistrationService;
import com.mallakhamb.platform.mongo.MongooseCompat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/** Admin accounts for other modules: one looked up by its email or id, and one registered. */
@Component
public class AdminAccounts {

    private final MongoTemplate mongo;
    private final MongooseCompat compat;
    private final RegistrationService registrations;

    public AdminAccounts(MongoTemplate mongo, MongooseCompat compat, RegistrationService registrations) {
        this.mongo = mongo;
        this.compat = compat;
        this.registrations = registrations;
    }

    /** {@code adminRepository.findByEmail(email)}. */
    public @Nullable Document findByEmail(String email) {
        return compat.findOne(
                mongo.getDb(),
                "Admin",
                compat.notDeleted("Admin", Map.of("email", email.toLowerCase(Locale.ROOT))),
                null);
    }

    /** {@code adminRepository.findById(id)}: is there one. */
    public boolean exists(Object id) {
        return compat.findOne(mongo.getDb(), "Admin", compat.notDeleted("Admin", Map.of("_id", id)), "_id") != null;
    }

    /** {@code authenticationService.register({ name, email, password, role: 'admin' }, 'admin')}: the new account's id. */
    public Object register(String name, String email, String password) {
        Map<String, Object> user = Map.of("name", name, "email", email, "password", password, "role", "admin");
        Map<?, ?> saved = (Map<?, ?>)
                Objects.requireNonNull(registrations.register(user, "admin").get("user"));
        return Objects.requireNonNull(saved.get("_id"));
    }
}
