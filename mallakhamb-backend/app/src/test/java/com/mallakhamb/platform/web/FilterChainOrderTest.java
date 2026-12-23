package com.mallakhamb.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.AbstractFilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletContextInitializerBeans;

/**
 * The whole servlet filter chain in the order Boot registers it, in production. There is no Spring Security filter
 * chain (only spring-security-crypto is a dependency): these filters are the security layers, in createApp.js's order
 * ({@link FilterOrder}). A new, dropped or moved filter fails here.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
            "NODE_ENV=production",
            "CORS_ORIGINS=https://app.example.test",
            "EMAIL_PROVIDER=none",
            "JWT_SECRET=chain-test-only-not-a-secret-0123456789abcdef0123456789",
            "CSRF_SECRET=chain-test-only-not-a-secret-csrf-0123456789abcdef",
            "MONGODB_URI=mongodb://127.0.0.1:1/twin_test_filter_chain_e2e"
        })
class FilterChainOrderTest {

    @Autowired
    ConfigurableListableBeanFactory beans;

    @Test
    void filtersRunInNodesMiddlewareOrder() {
        List<String> chain = new ArrayList<>();
        new ServletContextInitializerBeans(beans).forEach(bean -> {
            if (bean instanceof AbstractFilterRegistrationBean<?> filter && filter.isEnabled()) {
                chain.add(filter.getFilter().getClass().getSimpleName());
            }
        });
        assertThat(chain)
                .containsExactly(
                        "OrderedCharacterEncodingFilter",
                        "HelmetFilter",
                        "CompressionFilter",
                        "ExpressSendFilter",
                        "HttpsBackstopFilter",
                        "PrometheusFilter",
                        "CorsFilter",
                        "BodyParserFilter",
                        "CorrelationIdFilter",
                        "UrlHandlerFilter",
                        "CookieParserFilter",
                        "CsrfFilter",
                        "MongoSanitizeFilter",
                        "OrderedRequestContextFilter");
    }
}
