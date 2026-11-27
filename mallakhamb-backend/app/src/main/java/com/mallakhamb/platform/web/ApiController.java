package com.mallakhamb.platform.web;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.web.bind.annotation.RestController;

/**
 * A controller of Node routes: every mapping on it answers under both {@code /api} and {@code /api/v1}
 * ({@link WebPlatformConfig}), so its paths are the {@link ApiRoutes} constants, relative to the prefix.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@RestController
public @interface ApiController {}
