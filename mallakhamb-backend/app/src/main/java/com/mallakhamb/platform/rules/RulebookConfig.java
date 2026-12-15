package com.mallakhamb.platform.rules;

import com.mallakhamb.engines.rulebook.RulebookRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The rulebook editions as a bean (09 §2.3): loaded, read strictly and checked at startup, so a server with an
 * invalid rulebook does not start. Modules take a {@code Rulebook} from it (by {@code Competition.editionRef} from the
 * competition module, Stage 4) and pass it to the engines.
 */
@Configuration(proxyBeanMethods = false)
public class RulebookConfig {

    private static final Logger log = LoggerFactory.getLogger(RulebookConfig.class);

    @Bean
    RulebookRegistry rulebookRegistry() {
        RulebookRegistry registry = RulebookRegistry.load();
        log.info("Rulebooks loaded: {}", RulebookRegistry.EDITIONS);
        return registry;
    }
}
