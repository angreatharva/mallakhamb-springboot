package com.mallakhamb.modules.notification.infrastructure;

import com.mallakhamb.platform.json.JsValues;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * services/email/templates (otp, password-reset, notification) on the skeletons gen-email renders from Node: each
 * {@code {{field}}} filled raw, each {@code {{field.html}}} HTML-escaped (the message's newlines then {@code <br>}).
 */
public final class EmailTemplates {

    /** One email: what the providers send. */
    public record Email(String subject, String text, String html) {}

    private static final Pattern TOKEN = Pattern.compile("\\{\\{([a-zA-Z]+)(\\.html)?\\}\\}");
    private static final JsonNode SKELETONS = load();

    private EmailTemplates() {}

    private static JsonNode load() {
        try (InputStream in = EmailTemplates.class.getResourceAsStream("/email/templates.json")) {
            if (in == null) {
                throw new IllegalStateException("email/templates.json missing (npm run gen:email)");
            }
            return JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The templates' {@code esc}. */
    static String esc(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private static String fill(String skeleton, Map<String, String> values) {
        Matcher m = TOKEN.matcher(skeleton);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.getOrDefault(m.group(1), "");
            if (m.group(2) != null) {
                value = esc(value);
                if (m.group(1).equals("message")) {
                    value = value.replace("\n", "<br>");
                }
            }
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static Email render(String name, Map<String, String> values) {
        JsonNode t = SKELETONS.get(name);
        return new Email(
                fill(t.get("subject").asString(), values),
                fill(t.get("text").asString(), values),
                fill(t.get("html").asString(), values));
    }

    /** {@code userName || 'User'}. */
    private static String userName(@Nullable Object userName) {
        return JsValues.truthy(userName) ? JsValues.string(userName) : "User";
    }

    /** generateOTPEmail({ otp, userName, expiryMinutes }). */
    public static Email otp(Object otp, @Nullable Object userName, Object expiryMinutes) {
        return render(
                "otp",
                Map.of(
                        "otp", JsValues.string(otp),
                        "userName", userName(userName),
                        "expiryMinutes", JsValues.string(expiryMinutes)));
    }

    /** generatePasswordResetEmail({ userName }): the confirmation, without a reset link (no sender passes one). */
    public static Email passwordReset(@Nullable Object userName) {
        return render("password-reset", Map.of("userName", userName(userName)));
    }

    /** generateNotificationEmail({ userName, title, message }), without an action link (no sender passes one). */
    public static Email notification(@Nullable Object userName, Object title, Object message) {
        return render(
                "notification",
                Map.of(
                        "userName", userName(userName),
                        "title", JsValues.string(title),
                        "message", JsValues.string(message)));
    }

    /**
     * generateNotificationEmail({ userName, title, message, actionUrl, actionText }) with an action: the skeleton's empty
     * action line and button slot filled.
     */
    public static Email notification(
            @Nullable Object userName, Object title, Object message, String actionUrl, String actionText) {
        JsonNode t = SKELETONS.get("notification");
        String text = t.get("text")
                .asString()
                .replace("{{message}}\n\n\n\nBest", "{{message}}\n\n{{actionText}}: {{actionUrl}}\n\nBest");
        String html = t.get("html")
                .asString()
                .replace(
                        "</div>\n\n    \n    \n    <div class=\"footer\">",
                        "</div>\n\n    \n    <a href=\"{{actionUrl.html}}\" class=\"button\">{{actionText.html}}</a>\n    \n    \n    <div class=\"footer\">");
        Map<String, String> values = Map.of(
                "userName", userName(userName),
                "title", JsValues.string(title),
                "message", JsValues.string(message),
                "actionUrl", actionUrl,
                "actionText", actionText);
        return new Email(fill(t.get("subject").asString(), values), fill(text, values), fill(html, values));
    }
}
