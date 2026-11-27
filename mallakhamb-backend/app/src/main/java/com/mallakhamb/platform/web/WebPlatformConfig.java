package com.mallakhamb.platform.web;

import java.lang.reflect.Method;
import java.time.Clock;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.filter.UrlHandlerFilter;
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Routing as Express does it (02 §7):
 *
 * <ul>
 *   <li>every {@link ApiController} mapping answers under {@code /api} and {@code /api/v1} (Node mounts its API router
 *       at both, routes/index.js);
 *   <li>paths match case-insensitively (Express routers default to {@code caseSensitive: false});
 *   <li>a trailing slash is ignored ({@code strict: false}): the request is matched without it; error messages still
 *       quote the URL as sent ({@link CorrelationIdFilter#ORIGINAL_URL}).
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class WebPlatformConfig implements WebMvcConfigurer {

    /** The prefixes Node serves its API under, in the order it mounts them. */
    static final String[] API_PREFIXES = {"/api/v1", "/api"};

    @Override
    public void configurePathMatch(PathMatchConfigurer configurer) {
        PathPatternParser parser = new PathPatternParser();
        parser.setCaseSensitive(false);
        configurer.setPatternParser(parser);
    }

    @Bean
    WebMvcRegistrations apiPrefixRegistrations() {
        return new WebMvcRegistrations() {
            @Override
            public RequestMappingHandlerMapping getRequestMappingHandlerMapping() {
                return new ApiPrefixHandlerMapping();
            }
        };
    }

    @Bean
    FilterRegistrationBean<CorrelationIdFilter> correlationIdFilter(Clock clock) {
        FilterRegistrationBean<CorrelationIdFilter> bean = new FilterRegistrationBean<>(new CorrelationIdFilter(clock));
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        return bean;
    }

    /** After the correlation filter, which records the URL as sent before the slash is dropped. */
    @Bean
    FilterRegistrationBean<UrlHandlerFilter> trailingSlashFilter() {
        UrlHandlerFilter filter =
                UrlHandlerFilter.trailingSlashHandler("/**").wrapRequest().build();
        FilterRegistrationBean<UrlHandlerFilter> bean = new FilterRegistrationBean<>(filter);
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 110);
        return bean;
    }

    /** Adds Node's two API prefixes to the mappings of {@link ApiController} types. */
    static final class ApiPrefixHandlerMapping extends RequestMappingHandlerMapping {

        @Override
        protected @Nullable RequestMappingInfo getMappingForMethod(Method method, Class<?> handlerType) {
            RequestMappingInfo info = super.getMappingForMethod(method, handlerType);
            if (info == null || !AnnotatedElementUtils.hasAnnotation(handlerType, ApiController.class)) {
                return info;
            }
            return RequestMappingInfo.paths(API_PREFIXES)
                    .options(getBuilderConfiguration())
                    .build()
                    .combine(info);
        }
    }
}
