package uk.gegc.quizmaker.features.attempt.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveRulesV1;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.AdaptiveStrategy;

@Configuration(proxyBeanMethods = false)
public class AdaptiveStrategyConfiguration {
    @Bean AdaptiveStrategy adaptiveStrategy() { return new AdaptiveRulesV1(); }
}
