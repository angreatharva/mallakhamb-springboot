package com.mallakhamb.modules.identity.application;

import com.mallakhamb.modules.identity.domain.BcryptJs;
import com.mallakhamb.modules.identity.domain.Lockout;
import com.mallakhamb.modules.identity.infrastructure.JudgePanels;
import com.mallakhamb.modules.identity.infrastructure.UserAccounts;
import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.error.AuthenticationException;
import com.mallakhamb.platform.error.MessageKey;
import com.mallakhamb.platform.json.JsStrings;
import com.mallakhamb.platform.json.JsValues;
import com.mallakhamb.platform.metrics.Metrics;
import com.mallakhamb.platform.security.auth.TokenService;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bson.Document;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * {@code judgeService.loginJudge} (judge.service.js:113-259): a judge account's password login, landing in the
 * competition of its first active seat. Unlike the other logins an unexpected error is not turned into "Login failed":
 * it reaches the error handler (a 500), a non-string password included. Held to {@code contract/login.json} (K65).
 */
@Service
public class JudgeLoginService {

    private static final Logger log = LoggerFactory.getLogger(JudgeLoginService.class);

    private final UserAccounts accounts;
    private final JudgePanels panels;
    private final TokenService tokens;
    private final Clock clock;
    private final boolean lockoutEnabled;
    private final Lockout.Policy policy;
    private final Metrics metrics;

    public JudgeLoginService(
            UserAccounts accounts,
            JudgePanels panels,
            TokenService tokens,
            Clock clock,
            AppProperties properties,
            Metrics metrics) {
        this.metrics = metrics;
        this.accounts = accounts;
        this.panels = panels;
        this.tokens = tokens;
        this.clock = clock;
        this.lockoutEnabled = properties.security().accountRateLimitEnabled();
        this.policy = new Lockout.Policy(
                properties.security().maxLoginAttempts(), properties.security().lockoutDuration());
    }

    /** {@code { judge, token, competition, competitions }}. */
    public Map<String, Object> login(@Nullable Object email, @Nullable Object password) {
        String outcome = "failure";
        try {
            Map<String, Object> data = signIn(email, password);
            outcome = "success";
            return data;
        } catch (LoginRefused e) {
            outcome = "locked"; // the only refusal signIn raises
            throw e;
        } finally {
            metrics.login("judge", outcome);
        }
    }

    private Map<String, Object> signIn(@Nullable Object email, @Nullable Object password) {
        // String(email || '').trim().toLowerCase()
        String normalized = JsStrings.trim(JsValues.truthy(email) ? JsValues.string(email) : "")
                .toLowerCase(Locale.ROOT);
        Document account = accounts.findByEmail("judge", normalized, UserAccounts.LOGIN_SELECT);
        if (account == null) {
            BcryptJs.equalizeFailedLoginTiming(password);
            log.warn("Judge login failed: account not found");
            throw new AuthenticationException(MessageKey.INVALID_CREDENTIALS);
        }
        Object id = Objects.requireNonNull(account.get("_id"));
        if (Boolean.FALSE.equals(account.get("isActive"))) {
            log.warn("Judge login failed: Account inactive (judgeAccountId={})", id);
            throw new AuthenticationException(MessageKey.ACCOUNT_IS_INACTIVE);
        }
        long now = clock.millis();
        Lockout.State lockout = Lockout.check(lockoutEnabled, account.get("lockUntil"), now);
        if (lockout.isLocked()) {
            log.warn("Judge login failed: Account locked (judgeAccountId={})", id);
            throw LoginRefused.authentication(Lockout.message(lockout.remainingMinutes()));
        }
        // bcrypt.compare(password || '', account.password || ''): a non-string throws, uncaught
        boolean valid = BcryptJs.compare(or(password, ""), or(account.get("password"), ""));
        if (!valid) {
            Lockout.Failed next = Lockout.nextFailedAttempt(
                    lockoutEnabled, account.get("loginAttempts"), account.get("lockUntil"), policy, now);
            accounts.persistLockoutState("judge", id, next);
            log.warn("Judge login failed: Invalid password (judgeAccountId={}, locked={})", id, next.isLocked());
            if (next.isLocked()) {
                throw LoginRefused.authentication(Lockout.message(next.remainingMinutes()));
            }
            throw new AuthenticationException(MessageKey.INVALID_CREDENTIALS);
        }
        if (JsValues.truthy(account.get("loginAttempts")) || JsValues.truthy(account.get("lockUntil"))) {
            accounts.clearLockoutState("judge", id);
        }

        List<Document> assignments = panels.assignments(id);
        // competitionsFor: idStr of each seat's competition, empty ones dropped, first appearance kept
        Set<String> ids = new LinkedHashSet<>();
        for (Document a : assignments) {
            String c = idStr(a.get("competition"));
            if (!c.isEmpty()) {
                ids.add(c);
            }
        }
        String active = ids.isEmpty() ? null : ids.iterator().next();
        List<Document> competitions = ids.isEmpty() ? List.of() : panels.competitions(new ArrayList<>(ids));
        Document competition = null;
        for (Document c : competitions) {
            if (String.valueOf(c.get("_id")).equals(String.valueOf(active))) {
                competition = c;
                break;
            }
        }
        List<Document> activeAssignments = new ArrayList<>();
        for (Document a : assignments) {
            if (jsString(a, "competition").equals(String.valueOf(active))) {
                activeAssignments.add(a);
            }
        }
        String token = tokens.generate(String.valueOf(id), "judge", active, null, null);
        log.info("Judge logged in successfully (judgeAccountId={}, competitionId={})", id, active);

        Document primary = activeAssignments.isEmpty() ? null : activeAssignments.get(0);
        Map<String, Object> judge = new LinkedHashMap<>();
        judge.put("_id", id);
        copy(account, judge, "firstName");
        copy(account, judge, "lastName");
        judge.put("name", fullName(account));
        copy(account, judge, "email");
        judge.put("competition", active);
        judge.put("judgeType", orNull(primary, "judgeType"));
        judge.put("judgeNo", orNull(primary, "judgeNo"));
        judge.put("gender", orNull(primary, "gender"));
        judge.put("ageGroup", orNull(primary, "ageGroup"));
        Object types = primary == null ? null : primary.get("competitionTypes");
        judge.put("competitionTypes", JsValues.truthy(types) || types instanceof List<?> ? types : List.of());
        List<Map<String, Object>> all = new ArrayList<>();
        for (Document a : activeAssignments) {
            all.add(toClientAssignment(a));
        }
        judge.put("allAssignments", all);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("judge", judge);
        data.put("token", token);
        data.put("competition", competition);
        data.put("competitions", competitions);
        return data;
    }

    /** {@code toClientAssignment}: these keys, absent ones left out (JSON drops undefined). */
    public static Map<String, Object> toClientAssignment(Document a) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : List.of(
                "_id", "competition", "gender", "ageGroup", "competitionTypes", "apparatus", "judgeType", "judgeNo")) {
            copy(a, out, k);
        }
        return out;
    }

    /** {@code fullName(doc)}: the two halves that are truthy, joined with a space. */
    static String fullName(Document doc) {
        List<String> parts = new ArrayList<>();
        for (String k : List.of("firstName", "lastName")) {
            Object v = doc.get(k);
            if (JsValues.truthy(v)) {
                parts.add(JsValues.string(v));
            }
        }
        return JsStrings.trim(String.join(" ", parts));
    }

    /** objectid.util.js idStr: '' for none, else String(value._id ?? value). */
    private static String idStr(@Nullable Object value) {
        if (value == null) {
            return "";
        }
        Object inner = value instanceof Map<?, ?> m && m.get("_id") != null ? m.get("_id") : value;
        return JsValues.string(inner);
    }

    /** {@code String(doc.key)}: 'undefined' when the key is absent. */
    private static String jsString(Document doc, String key) {
        return doc.containsKey(key) ? JsValues.string(doc.get(key)) : "undefined";
    }

    /** {@code primary?.key || null}. */
    private static @Nullable Object orNull(@Nullable Document primary, String key) {
        Object v = primary == null ? null : primary.get(key);
        return JsValues.truthy(v) ? v : null;
    }

    /** {@code value || fallback}. */
    private static Object or(@Nullable Object value, Object fallback) {
        return JsValues.truthy(value) ? Objects.requireNonNull(value) : fallback;
    }

    private static void copy(Map<String, Object> from, Map<String, Object> to, String key) {
        if (from.containsKey(key)) {
            to.put(key, from.get(key));
        }
    }
}
