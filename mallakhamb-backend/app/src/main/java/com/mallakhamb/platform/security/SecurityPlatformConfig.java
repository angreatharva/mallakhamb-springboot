package com.mallakhamb.platform.security;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.security.csrf.CsrfFilter;
import com.mallakhamb.platform.security.csrf.CsrfTokens;
import com.mallakhamb.platform.web.FilterOrder;
import java.time.Clock;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** createApp's cookie parser and CSRF layers, after the correlation middleware, in its order ({@link FilterOrder}). */
@Configuration(proxyBeanMethods = false)
public class SecurityPlatformConfig {

    @Bean
    CsrfTokens csrfTokens(AppProperties properties, Clock clock) {
        return new CsrfTokens(properties.jwt().secret(), clock);
    }

    @Bean
    FilterRegistrationBean<CookieParserFilter> cookieParserFilter() {
        FilterRegistrationBean<CookieParserFilter> bean = new FilterRegistrationBean<>(new CookieParserFilter());
        bean.setOrder(FilterOrder.COOKIES);
        return bean;
    }

    /** {@code security.csrfEnabled} (CSRF_ENABLED, on by default since 2026-08-08). */
    @Bean
    FilterRegistrationBean<CsrfFilter> csrfFilter(CsrfTokens tokens, AppProperties properties) {
        FilterRegistrationBean<CsrfFilter> bean = new FilterRegistrationBean<>(new CsrfFilter(tokens));
        bean.setOrder(FilterOrder.CSRF);
        bean.setEnabled(properties.security().csrfEnabled());
        return bean;
    }
}
