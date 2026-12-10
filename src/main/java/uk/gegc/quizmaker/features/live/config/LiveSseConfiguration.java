package uk.gegc.quizmaker.features.live.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import uk.gegc.quizmaker.features.live.application.LiveEventSubscription;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = {LiveEventSubscription.ENABLED, LiveJoinProperties.ENABLED,
        LiveResumeService.HTTP_ENABLED, "quizmaker.live.outbox.enabled"}, havingValue = "true")
class LiveSseConfiguration {
    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor liveSseWriters() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(512);
        executor.setThreadNamePrefix("live-sse-writer-");
        return executor;
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor liveSseAcceptanceWorkers() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("live-sse-accept-");
        return executor;
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor liveSseClosers() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(512);
        executor.setThreadNamePrefix("live-sse-close-");
        return executor;
    }

    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler liveSseHeartbeatScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("live-sse-heartbeat-");
        return scheduler;
    }
}
