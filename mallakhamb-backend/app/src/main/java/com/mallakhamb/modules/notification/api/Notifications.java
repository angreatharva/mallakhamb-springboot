package com.mallakhamb.modules.notification.api;

import com.mallakhamb.kernel.vocabulary.EmailSendLogKind;
import com.mallakhamb.modules.notification.application.EmailService;
import com.mallakhamb.modules.notification.infrastructure.EmailTemplates;
import com.mallakhamb.platform.json.JsValues;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * otp.service.js, the account mail: each email is started in the background and never fails the request that sent it
 * ({@code _sendInBackground}). The other modules' notices (a coach told a Player ID, level teams, qualifiers) join
 * this class with those modules.
 */
// the send's outcome (a future) is read only where a log row records it; the other notices leave it
@SuppressWarnings("FutureReturnValueIgnored")
@Component
public class Notifications {

    private final EmailService email;

    public Notifications(EmailService email) {
        this.email = email;
    }

    /** {@code user.email || user.username}. */
    private static String addressOf(Map<String, ?> user) {
        Object to = JsValues.or(user.get("email"), user.get("username"));
        return JsValues.truthy(to) ? JsValues.string(to) : "";
    }

    /** {@code user.name || user.firstName || user.username || 'User'}. */
    private static Object nameOf(Map<String, ?> user) {
        Object name = JsValues.or(user.get("name"), user.get("firstName"), user.get("username"));
        return name != null && JsValues.truthy(name) ? name : "User";
    }

    /** generateAndSendOTP's email: the reset code, valid for {@code expiryMinutes}. */
    public CompletableFuture<String> resetCode(Map<String, ?> user, String code, int expiryMinutes) {
        return email.inBackground(
                "OTP",
                addressOf(user),
                EmailTemplates.otp(code, nameOf(user), expiryMinutes),
                EmailSendLogKind.PASSWORD_RESET.wire());
    }

    /** notifyPasswordChanged(user): the password-reset confirmation. */
    public void passwordChanged(Map<String, ?> user) {
        email.inBackground(
                "password-changed notice",
                addressOf(user),
                EmailTemplates.passwordReset(nameOf(user)),
                EmailSendLogKind.PASSWORD_CHANGED.wire());
    }

    /** sendEmailChangeCode(to, { userName, code, expiryMinutes }): to the new address. */
    public CompletableFuture<String> emailChangeCode(String to, String userName, String code, int expiryMinutes) {
        String message = String.join(
                "\n",
                "Your confirmation code is " + code + ".",
                "",
                "Enter it on your profile page within " + expiryMinutes
                        + " minutes to use this address for your Mallakhamb account.",
                "If you did not ask for this, ignore this email — nothing changes.");
        return email.inBackground(
                "email-change code",
                to,
                EmailTemplates.notification(userName, "Confirm your new email address", message),
                EmailSendLogKind.EMAIL_CHANGE.wire());
    }

    /** notifyEmailChanged(to, { userName, newEmail }): to the address being replaced. */
    public void emailChanged(String to, String userName, @Nullable Object newEmail) {
        String message = String.join(
                "\n",
                "The email on your Mallakhamb account is now " + JsValues.string(newEmail) + ".",
                "",
                "If you did not make this change, reset your password and contact the organisers.");
        email.inBackground(
                "email-changed notice",
                to,
                EmailTemplates.notification(userName, "Your email address was changed", message),
                EmailSendLogKind.EMAIL_CHANGE.wire());
    }

    /**
     * notifyPlayerLoginIds(to, players, reason): a new player's own Player ID ({@code registered}), or every child's
     * under a guardian's address ({@code reminder}). Nothing when there is no address or no Player ID.
     */
    public void playerLoginIds(@Nullable Object to, List<? extends Map<String, ?>> players, boolean registered) {
        List<String> lines = new ArrayList<>();
        for (Map<String, ?> p : players) {
            if (JsValues.truthy(p.get("loginId"))) {
                List<String> name = new ArrayList<>();
                for (String k : List.of("firstName", "lastName")) {
                    if (JsValues.truthy(p.get(k))) {
                        name.add(JsValues.string(p.get(k)));
                    }
                }
                lines.add(String.join(" ", name) + ": " + JsValues.string(p.get("loginId")));
            }
        }
        if (!JsValues.truthy(to) || lines.isEmpty()) {
            return;
        }
        List<String> message = new ArrayList<>();
        message.add(
                registered
                        ? "Your player account is ready. Sign in with this Player ID and the password you chose:"
                        : "Someone asked for the Player IDs registered with this email address:");
        message.add("");
        message.addAll(lines);
        message.add("");
        message.add(
                registered
                        ? "Keep it somewhere safe. Your coach can also see it on the team roster."
                        : "Sign in with the Player ID. To reset a password, choose \"Forgot password\" and enter the"
                                + " Player ID.");
        email.inBackground(
                "Player ID",
                JsValues.string(to),
                EmailTemplates.notification(
                        registered ? players.getFirst().get("firstName") : "there",
                        registered ? "Your Player ID" : "Your Player IDs",
                        String.join("\n", message)),
                EmailSendLogKind.PLAYER_ID.wire());
    }

    /** {@code emailService.sendNotification(to, { userName, title, message, actionUrl, actionText })}, with no kind. */
    public void notice(
            String what,
            String to,
            String userName,
            String title,
            String message,
            String actionUrl,
            String actionText) {
        email.inBackground(
                what,
                to,
                EmailTemplates.notification(userName, title, message, actionUrl, actionText),
                EmailSendLogKind.OTHER.wire());
    }

    /** A coach of a team the player has at another level, for {@link #levelTeamSet}. */
    public record OtherCoach(Map<String, ?> coach, String teamName, String levelName) {}

    /**
     * notifyLevelTeamSet({ player, teamName, levelName, others }): to the player (their own or guardian address) and to
     * each other coach once (the caller has looked them up; one with no address is skipped).
     */
    public void levelTeamSet(Map<String, ?> player, String teamName, String levelName, List<OtherCoach> others) {
        List<String> name = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(player.get(k))) {
                name.add(JsValues.string(player.get(k)));
            }
        }
        String who = String.join(" ", name);
        Object loginId = player.get("loginId");
        String line = who + " (Player ID " + (JsValues.truthy(loginId) ? JsValues.string(loginId) : "—")
                + ") is now registered with " + teamName + " for " + levelName + " competitions.";
        String finalNote = "A team is final for each level. Their teams at other levels do not change.";
        if (JsValues.truthy(player.get("email"))) {
            email.inBackground(
                    "Level team set",
                    JsValues.string(player.get("email")),
                    EmailTemplates.notification(
                            JsValues.truthy(player.get("firstName")) ? player.get("firstName") : "there",
                            levelName + " team: " + teamName,
                            String.join(
                                    "\n",
                                    line,
                                    "",
                                    finalNote,
                                    "",
                                    "If this is a mistake, please contact the competition office.")),
                    EmailSendLogKind.LEVEL_TEAM.wire());
        }
        for (OtherCoach other : others) {
            Map<String, ?> coach = other.coach();
            if (!JsValues.truthy(coach.get("email"))) {
                continue;
            }
            email.inBackground(
                    "Level team set (other coach)",
                    JsValues.string(coach.get("email")),
                    EmailTemplates.notification(
                            JsValues.truthy(coach.get("firstName")) ? coach.get("firstName") : "Coach",
                            who + ": " + levelName + " team set",
                            String.join(
                                    "\n",
                                    line,
                                    "",
                                    "They stay with your team, " + other.teamName() + ", for " + other.levelName()
                                            + ".",
                                    finalNote)),
                    EmailSendLogKind.LEVEL_TEAM.wire());
        }
    }

    /**
     * notifyCoachOfPlayerId(coachId, player, reason, teamName): a player the coach registered ({@code registered}) or
     * who joined their team has no email, so the Player ID goes to the coach (one with no address is skipped).
     */
    public void coachPlayerId(Map<String, ?> coach, Map<String, ?> player, boolean registered, String teamName) {
        if (!JsValues.truthy(player.get("loginId")) || !JsValues.truthy(coach.get("email"))) {
            return;
        }
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            if (JsValues.truthy(player.get(k))) {
                parts.add(JsValues.string(player.get(k)));
            }
        }
        String name = String.join(" ", parts);
        String team = teamName.isEmpty() ? "" : " (" + teamName + ")";
        String message = String.join(
                "\n",
                registered
                        ? "You registered " + name + team
                                + ". They have no email address, so their sign-in details come to you:"
                        : name + " has joined your team" + team
                                + ". They have no email address, so their Player ID comes to you:",
                "",
                "Player ID: " + JsValues.string(player.get("loginId")),
                "",
                registered
                        ? "Their password is your default player password, which you can see on your profile. Please"
                                + " pass both on to the player."
                        : "Please keep it for them. If they forget their password, they can ask for a reset, which you"
                                + " approve from your dashboard.");
        email.inBackground(
                "Coach Player ID",
                JsValues.string(coach.get("email")),
                EmailTemplates.notification(
                        JsValues.truthy(coach.get("firstName")) ? coach.get("firstName") : "Coach",
                        "Player ID for " + name,
                        message),
                EmailSendLogKind.PLAYER_ID.wire());
    }

    /** A player of an imported sheet: the name and Player ID that go in the coach's one list. */
    public record ListedPlayer(String name, String loginId) {}

    /**
     * notifyCoachOfPlayerIds(coachId, players, teamName, competitionName): every Player ID of one walk-in Excel import
     * in ONE email to the coach (nothing without players or a coach address). Never carries a password.
     */
    public void coachPlayerIds(
            Map<String, ?> coach, List<ListedPlayer> players, String teamName, String competitionName) {
        if (players.isEmpty() || !JsValues.truthy(coach.get("email"))) {
            return;
        }
        String team = teamName.isEmpty() ? "" : " (" + teamName + ")";
        String meet = competitionName.isEmpty() ? "" : " for " + competitionName;
        List<String> message = new ArrayList<>();
        message.add("These players" + team + " were registered and entered" + meet
                + " at the competition desk. They have no email address, so their Player IDs come to you:");
        message.add("");
        for (ListedPlayer p : players) {
            message.add(p.name() + ": " + p.loginId());
        }
        message.add("");
        message.add("A new player's password is your default player password, which you can see on your profile. A"
                + " player who already had a Player ID keeps their own password. Please pass these on to the"
                + " players.");
        email.inBackground(
                "Coach Player IDs",
                JsValues.string(coach.get("email")),
                EmailTemplates.notification(
                        JsValues.truthy(coach.get("firstName")) ? coach.get("firstName") : "Coach",
                        players.size() + " Player ID" + (players.size() == 1 ? "" : "s") + team,
                        String.join("\n", message)),
                EmailSendLogKind.PLAYER_ID.wire());
    }

    /**
     * notifyCoachOfQualifiers({ coachId, competitionName, finalLabel, teamName, players }): the caller has looked the
     * coach up; nothing without players or a coach address. One email per final per coach.
     */
    public void coachQualifiers(
            Map<String, ?> coach,
            String competitionName,
            String finalLabel,
            String teamName,
            List<? extends Map<String, ?>> players) {
        if (players.isEmpty() || !JsValues.truthy(coach.get("email"))) {
            return;
        }
        List<String> message = new ArrayList<>();
        message.add(competitionName + ": these " + teamName + " players qualified for " + finalLabel + ":");
        message.add("");
        for (Map<String, ?> p : players) {
            Object name = p.get("name");
            message.add("- "
                    + JsValues.string(JsValues.truthy(name) ? name : "").replaceAll("(?i)&#x27;", "'")
                    + (JsValues.truthy(p.get("replacement")) ? " (replacing a withdrawn qualifier)" : ""));
        }
        message.add("");
        message.add("They are entered automatically. See the Finals list on your dashboard for the running order once"
                + " the lots are drawn.");
        email.inBackground(
                "Final qualifiers",
                JsValues.string(coach.get("email")),
                EmailTemplates.notification(
                        JsValues.truthy(coach.get("firstName")) ? coach.get("firstName") : "Coach",
                        "Qualified: " + finalLabel,
                        String.join("\n", message)),
                EmailSendLogKind.QUALIFIERS.wire());
    }

    /** getQuotaStatus(): the shared 24 h count, the limit and the flag, for the Help Desk banner. */
    public Map<String, Object> quotaStatus() {
        return email.quotaStatus();
    }

    /** ledger.updateSettings: the daily limit and the reserve (Super Admin); the values before. */
    public com.mallakhamb.modules.notification.application.EmailLedger.Settings updateEmailSettings(
            int dailyLimit, int reserve, Object actorId) {
        return email.ledger().updateSettings(dailyLimit, reserve, actorId);
    }

    /** The provider's own check, for system health. */
    public String status() {
        return email.status();
    }
}
