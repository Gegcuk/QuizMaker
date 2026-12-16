package uk.gegc.quizmaker.features.recording.application.impl;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import uk.gegc.quizmaker.features.attempt.audit.application.impl.ExecutionAuditServiceImpl;
import uk.gegc.quizmaker.features.attempt.audit.infra.JdbcExecutionAuditRepository;
import uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingRecoveryRepository;
import uk.gegc.quizmaker.features.recording.infra.repository.JdbcRecordingSourceRepository;

/** Reopen only the recovery graph with a new datasource, storage and evidence clients. */
@TestConfiguration(proxyBeanMethods = false)
@Import({RecordingRecoveryServiceImpl.class, RecordingRemovalWriter.class, RecordingMetrics.class,
        RecordingTransactions.class, JdbcRecordingSourceRepository.class, JdbcRecordingInspectionRepository.class,
        JdbcRecordingRecoveryRepository.class, ExecutionAuditServiceImpl.class, JdbcExecutionAuditRepository.class})
public class RecordingReplayTestConfig {}
