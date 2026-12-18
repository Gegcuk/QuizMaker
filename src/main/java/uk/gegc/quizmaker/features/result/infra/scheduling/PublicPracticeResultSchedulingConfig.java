package uk.gegc.quizmaker.features.result.infra.scheduling;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "quizmaker.attempts.practice-flow-enabled", havingValue = "true")
public class PublicPracticeResultSchedulingConfig {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler publicPracticeResultExecutor(Environment environment) {
        for (String adapter : List.of("flat-delivery", "participant-view", "response-acceptance",
                "response-batch", "practice-feedback", "submission")) {
            String property = "quizmaker.attempts." + adapter + "-enabled";
            // Match @ConditionalOnProperty(havingValue = "true") on the corresponding controller.
            if (!"true".equalsIgnoreCase(environment.getProperty(property))) {
                throw new IllegalStateException("Public practice requires " + property);
            }
        }
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("public-practice-result-");
        return scheduler;
    }
}
