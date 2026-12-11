package uk.gegc.quizmaker.features.attempt.audit.infra;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "quizmaker.execution-audit.export.enabled", havingValue = "true")
public class ExecutionAuditSchedulingConfig {
    @Bean(defaultCandidate = false)
    public ThreadPoolTaskScheduler executionAuditExecutor() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("execution-audit-");
        return scheduler;
    }
}
