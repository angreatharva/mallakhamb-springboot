package com.mallakhamb.platform.access;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Who may call a route: the {@link Capability} of its Node route (route-security.json). A method's annotation wins
 * over its class's. Enforced by {@code AccessInterceptor}: Node's {@code authenticate}, then its role guards.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Requires {
    Capability value();
}
