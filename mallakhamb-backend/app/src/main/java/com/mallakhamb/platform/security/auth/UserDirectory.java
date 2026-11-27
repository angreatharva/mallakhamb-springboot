package com.mallakhamb.platform.security.auth;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Node's {@code authenticationService.getRepositoryByType(userType).findById(userId)} (utils/auth/
 * user-repository-resolver.js): the account a token names. Throws for a user type Node has no repository for (Node
 * throws too: a 500), returns null when there is no such account.
 */
public interface UserDirectory {

    @Nullable Map<String, Object> findById(@Nullable Object userType, @Nullable Object userId);
}
