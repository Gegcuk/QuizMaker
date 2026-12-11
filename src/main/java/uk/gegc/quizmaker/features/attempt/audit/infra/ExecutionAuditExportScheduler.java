package uk.gegc.quizmaker.features.attempt.audit.infra;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditExportService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAuditException;

@Component
@ConditionalOnProperty(name = "quizmaker.execution-audit.export.enabled", havingValue = "true")
public class ExecutionAuditExportScheduler {
    private static final Logger log = LoggerFactory.getLogger(ExecutionAuditExportScheduler.class);
    private final ExecutionAuditExportService export;

    public ExecutionAuditExportScheduler(ExecutionAuditExportService export) {
        this.export = export;
    }

    @Scheduled(fixedDelayString = "${quizmaker.execution-audit.export.poll-delay:1000}", scheduler = "executionAuditExecutor")
    public void poll() {
        run(export::poll);
    }

    @Scheduled(fixedDelayString = "${quizmaker.execution-audit.export.poll-delay:1000}", scheduler = "executionAuditExecutor")
    public void monitorLag() {
        run(export::monitorLag);
    }

    private void run(Runnable operation) {
        try {
            operation.run();
        } catch (ExecutionAuditException failure) {
            log.warn("Execution audit background task stopped: {}", failure.reason());
        }
    }
}
