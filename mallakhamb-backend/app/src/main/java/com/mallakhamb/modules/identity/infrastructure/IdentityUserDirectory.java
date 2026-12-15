package com.mallakhamb.modules.identity.infrastructure;

import com.mallakhamb.platform.security.auth.UserDirectory;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * The account a token names, as the auth middleware loads it: {@code getRepositoryByType(userType).findById(userId)}
 * with the default projection, so {@code req.user} never carries a password, lockout counter or reset code.
 */
@Component
public class IdentityUserDirectory implements UserDirectory {

    private final UserAccounts accounts;

    public IdentityUserDirectory(UserAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public @Nullable Map<String, Object> findById(@Nullable Object userType, @Nullable Object userId) {
        return accounts.findById(userType, userId, null);
    }
}
