package uk.gegc.quizmaker.features.live.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "quizmaker.live.scoring.enabled", havingValue = "true")
public class LiveScoringSchedulingConfig {
    @Bean(defaultCandidate = false)
    public ThreadPoolTaskScheduler liveScoringSchedulerExecutor() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("live-scoring-");
        return scheduler;
    }
}
