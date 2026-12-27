package com.kb.security;

import com.kb.common.ApiException;

/**
 * Request-scoped current user. Cleared by JwtAuthFilter in a finally block.
 */
public final class UserContext {

    private static final ThreadLocal<AuthUser> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(AuthUser user) {
        HOLDER.set(user);
    }

    public static AuthUser get() {
        return HOLDER.get();
    }

    public static Long requireUserId() {
        AuthUser user = HOLDER.get();
        if (user == null) {
            throw ApiException.unauthorized("未登录或登录已过期");
        }
        return user.userId();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
