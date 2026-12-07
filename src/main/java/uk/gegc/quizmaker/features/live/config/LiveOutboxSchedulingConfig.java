package uk.gegc.quizmaker.features.live.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "quizmaker.live.outbox.enabled", havingValue = "true")
public class LiveOutboxSchedulingConfig {
    @Bean(defaultCandidate = false)
    public ThreadPoolTaskScheduler liveOutboxScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("live-outbox-");
        return scheduler;
    }
}
