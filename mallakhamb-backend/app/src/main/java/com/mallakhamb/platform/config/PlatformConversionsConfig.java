package com.mallakhamb.platform.config;

import com.mallakhamb.platform.json.KernelJacksonModule;
import com.mallakhamb.platform.mongo.MongoConversions;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;

/** Registers the kernel's JSON and Mongo conversions with Spring Boot's Jackson and Spring Data MongoDB. */
@Configuration(proxyBeanMethods = false)
public class PlatformConversionsConfig {

    @Bean
    KernelJacksonModule kernelJacksonModule() {
        return new KernelJacksonModule();
    }

    @Bean
    MongoCustomConversions mongoCustomConversions() {
        return MongoConversions.customConversions();
    }
}
