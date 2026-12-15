package com.mallakhamb.modules.registration.api;

import com.mallakhamb.modules.registration.application.PlayerTeams;
import java.util.Map;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** player-team.service.js for other modules: a player's team at a level, final once set, and roster adds. */
@Component
public class RosterRules {

    private final PlayerTeams playerTeams;

    public RosterRules(PlayerTeams playerTeams) {
        this.playerTeams = playerTeams;
    }

    /** teamAtLevel(player, level): the id of the team holding the player at the level, or null. */
    public static @Nullable String teamAtLevel(Map<String, ?> player, @Nullable Object level) {
        return PlayerTeams.teamAtLevel(player, level);
    }

    /** holdsAnyLevel(player, teamId). */
    public static boolean holdsAnyLevel(Map<String, ?> player, Object teamId) {
        return PlayerTeams.holdsAnyLevel(player, teamId);
    }

    /** assertRosterAdd(player, teamId): 409 when another team has the player, as their team or at a level. */
    public void assertRosterAdd(Map<String, ?> player, Object teamId) {
        playerTeams.assertRosterAdd(player, teamId);
    }

    /** setTeamAtLevel({ player, teamId, level, actor, via }): the player after the hold (409 when another holds it). */
    public Document setTeamAtLevel(
            Document player, Object teamId, Object level, Object actorId, String actorType, String via) {
        return playerTeams
                .setTeamAtLevel(player, teamId, level, new PlayerTeams.Actor(actorId, actorType), via)
                .player();
    }
}
