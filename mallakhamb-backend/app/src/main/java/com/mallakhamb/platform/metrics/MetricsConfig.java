package com.mallakhamb.platform.metrics;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.web.FilterOrder;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The metrics layer, where createApp mounts it ({@link FilterOrder#METRICS}). */
@Configuration(proxyBeanMethods = false)
class MetricsConfig {

    @Bean
    FilterRegistrationBean<PrometheusFilter> prometheusFilter(Metrics metrics, AppProperties properties) {
        FilterRegistrationBean<PrometheusFilter> bean = new FilterRegistrationBean<>(new PrometheusFilter(
                metrics, new RouteLabels(), properties.observability().metricsTokens()));
        bean.setOrder(FilterOrder.METRICS);
        return bean;
    }
}
