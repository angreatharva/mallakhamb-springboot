package com.mallakhamb.platform.config;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;

/**
 * Node's configuration at startup: {@link AppProperties} is read as config-manager {@code load()} reads it and
 * validated as {@code validate()} does, so the context refuses to start where Node's process would exit.
 *
 * <p>The variables are Node's environment-variable names. They come from Spring's {@code Environment}: in production
 * that is the process environment (systemd's {@code EnvironmentFile}), in tests the test-only values in
 * {@code src/test/resources/config/application.yaml}. Only names written like environment variables count.
 */
@Configuration(proxyBeanMethods = false)
public class AppPropertiesConfig {

    private static final Pattern ENV_NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

    @Bean
    NodeEnv nodeEnv(ConfigurableEnvironment environment) {
        Map<String, String> vars = new TreeMap<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> e) {
                for (String name : e.getPropertyNames()) {
                    if (ENV_NAME.matcher(name).matches() && !vars.containsKey(name)) {
                        String value = environment.getProperty(name);
                        if (value != null) {
                            vars.put(name, value);
                        }
                    }
                }
            }
        }
        return new NodeEnv(vars);
    }

    @Bean
    AppProperties appProperties(NodeEnv env) {
        return AppPropertiesValidator.validate(AppPropertiesReader.read(env));
    }
}
