package com.mallakhamb.modules.identity.api;

import com.mallakhamb.modules.identity.application.CoachTeamService;
import com.mallakhamb.modules.identity.application.LoginService;
import com.mallakhamb.modules.identity.application.RegistrationService;
import com.mongodb.client.MongoDatabase;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Player accounts for other modules: a coach's default player password, and a player created as Node creates one. */
@Component
public class PlayerAccounts {

    private final CoachTeamService coaches;
    private final RegistrationService registrations;

    public PlayerAccounts(CoachTeamService coaches, RegistrationService registrations) {
        this.coaches = coaches;
        this.registrations = registrations;
    }

    /** {@code getDefaultPassword(coachId).password}: null when none is set or it cannot be read. */
    public @Nullable String defaultPassword(Object coachId) {
        return coaches.getDefaultPassword(coachId).get("password") instanceof String p ? p : null;
    }

    /** {@code playerRepository.create(data)}: the Player ID hook, the password hashed, inserted. */
    public Document create(Map<String, Object> data) {
        return registrations.createPlayer(data);
    }

    /** {@code playerRepository.create([data], { session })}: the same in a transaction ({@code db} is bound to it). */
    public Document create(MongoDatabase db, Map<String, Object> data) {
        return registrations.createPlayer(db, data);
    }

    /** {@code new Player(data).validate()}: what {@link #create} would refuse, and nothing stored. */
    public void validate(Map<String, Object> data) {
        registrations.validatePlayer(data);
    }

    /** {@code playerRepository.isEmailTaken(email)}: the address is some player's own. */
    public boolean isEmailTaken(String email) {
        return registrations.playerEmailTaken(email);
    }

    /** {@code stripSensitiveFields(player)}: a copy without the credential, counter and reset fields. */
    public static Map<String, Object> stripSensitiveFields(Map<String, Object> player) {
        return LoginService.stripSensitiveFields(player);
    }
}
