package com.mallakhamb.platform.web.edge;

import com.mallakhamb.platform.config.AppProperties;
import com.mallakhamb.platform.web.FilterOrder;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The layers createApp mounts before the body parser, in its order ({@link FilterOrder}): nonce and Helmet,
 * compression, the HTTPS backstop (production only), CORS. Express's {@code res.send} sits between compression and
 * the backstop.
 */
@Configuration(proxyBeanMethods = false)
public class EdgeConfig {

    @Bean
    NodeHeaders nodeHeaders() {
        return NodeHeaders.load();
    }

    @Bean
    FilterRegistrationBean<HelmetFilter> helmetFilter(NodeHeaders headers, AppProperties properties) {
        FilterRegistrationBean<HelmetFilter> bean = new FilterRegistrationBean<>(
                new HelmetFilter(headers, properties.server().nodeEnv()));
        bean.setOrder(FilterOrder.HELMET);
        return bean;
    }

    /** Also on error dispatches, which write a body Node would have compressed. */
    @Bean
    FilterRegistrationBean<CompressionFilter> compressionFilter(NodeHeaders headers) {
        FilterRegistrationBean<CompressionFilter> bean = new FilterRegistrationBean<>(new CompressionFilter(headers));
        bean.setOrder(FilterOrder.COMPRESSION);
        bean.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR);
        return bean;
    }

    @Bean
    FilterRegistrationBean<HttpsBackstopFilter> httpsBackstopFilter(AppProperties properties) {
        FilterRegistrationBean<HttpsBackstopFilter> bean = new FilterRegistrationBean<>(new HttpsBackstopFilter());
        bean.setOrder(FilterOrder.HTTPS_BACKSTOP);
        bean.setEnabled("production".equals(properties.server().nodeEnv())); // createApp: process.env.NODE_ENV only
        return bean;
    }

    @Bean
    FilterRegistrationBean<CorsFilter> corsFilter(NodeHeaders headers, AppProperties properties) {
        FilterRegistrationBean<CorsFilter> bean = new FilterRegistrationBean<>(new CorsFilter(
                headers, properties.server().nodeEnv(), properties.server().corsOrigins()));
        bean.setOrder(FilterOrder.CORS);
        return bean;
    }
}
