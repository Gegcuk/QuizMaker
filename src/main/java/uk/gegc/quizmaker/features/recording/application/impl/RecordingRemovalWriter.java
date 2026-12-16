package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.audit.application.ExecutionAuditService;
import uk.gegc.quizmaker.features.attempt.audit.domain.ExecutionAudit;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.*;
import uk.gegc.quizmaker.features.recording.application.RecordingRetentionAuthority.*;
import uk.gegc.quizmaker.features.recording.domain.RecordingHistory;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository.Job;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingRecoveryRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingRecoveryRepository.Receipt;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Row;

import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.domain.RecordingHistory.require;

@Component
@RequiredArgsConstructor
final class RecordingRemovalWriter {
    private final Optional<RecordingRetentionAuthority> authority;
    private final RecordingRecoveryRepository records;
    private final RecordingInspectionRepository inspections;
    private final ExecutionAuditService audit;
    private final Clock clock;
    private final RecordingMetrics metrics;

    void requireInventory(boolean preview) {
        if (!authority.orElseThrow().lockInventory(preview ? Action.PREVIEW : Action.REMOVE)) throw new Rejected(DENIED);
    }

    Grant grant(Key key, Action action) {
        Grant grant = authority.orElseThrow().lock(key, action);
        if (grant == null || !key.equals(grant.key()) || grant.actor() == null) throw new Rejected(DENIED);
        require(grant.temporaryPolicy() == 1 && grant.protectionVersion() >= 0);
        if (action != Action.REPORT) {
            require(grant.protection() == Protection.CLEAR
                    || action == Action.REPLAY && grant.protection() == Protection.SCHEDULED_HOLD);
            require(grant.auditUntil() != null && grant.auditUntil().isAfter(clock.instant()));
        }
        return grant;
    }

    Submission submission(Row row) {
        return RecordingHistory.submission(row, inspections.lock(row.key().revision()).orElse(null));
    }

    Intent prepare(Row row, Grant grant, boolean preview) {
        require(row.deleting() && row.fact() != null && !row.fact().recoveryRequired());
        Receipt prior = records.receipt(row.key().revision()).orElse(null);
        if (prior != null) {
            require(prior.erasedAt() == null && prior.version() == row.fact().version()
                    && prior.policy() == grant.temporaryPolicy() && prior.protection() <= grant.protectionVersion());
            metrics.recovery("PENDING", prior.startedAt(), clock.instant());
            return RecordingHistory.validate(
                    new Intent(row.fact(), prior.policy(), prior.protection(), prior.startedAt(), submission(row)));
        }
        Intent intent = RecordingHistory.validate(
                new Intent(row.fact(), grant.temporaryPolicy(), grant.protectionVersion(), clock.instant(), submission(row)));
        if (!preview) {
            Receipt receipt = start(row.key(), intent);
            audit(grant, UUID.randomUUID(), receipt.auditId());
        }
        return intent;
    }

    Job recheck(Row row, Grant grant, Intent intent, Grant authorized) {
        // Keep the first journal identity across retries. The grant must stay current
        // for this attempt, including when a scheduled hold has since been released.
        Job job = inspections.lock(row.key().revision()).orElse(null);
        if (!row.deleting() || !intent.terminal().equals(row.fact())
                || !intent.submission().equals(RecordingHistory.submission(row, job))
                || !authorized.actor().equals(grant.actor()) || authorized.protectionVersion() != grant.protectionVersion()) {
            throw new Rejected(CONFLICT);
        }
        verifyReceipt(records.receipt(row.key().revision()).orElseThrow(() -> new Rejected(CONFLICT)), intent);
        return RecordingHistory.terminalInspection(intent.terminal(), job);
    }

    private Receipt start(Key key, Intent intent) {
        Receipt receipt = new Receipt(intent.terminal().version(), intent.policy(), intent.protectionVersion(),
                intent.startedAt(), null, UUID.randomUUID());
        records.start(key.revision(), receipt);
        return receipt;
    }

    void verifyReceipt(Receipt receipt, Intent intent) {
        require(receipt.version() == intent.terminal().version() && receipt.policy() == intent.policy()
                && receipt.protection() == intent.protectionVersion() && receipt.startedAt().equals(intent.startedAt())
                && receipt.erasedAt() == null);
    }

    void finish(Grant grant, Removal removal, boolean replay) {
        Key key = grant.key();
        Intent intent = removal.intent();
        Receipt receipt = records.receipt(key.revision()).orElseGet(() -> {
            require(replay);
            return start(key, intent);
        });
        verifyReceipt(receipt, intent);
        records.finish(key.revision(), removal.erasedAt());
        audit(grant, replay ? UUID.randomUUID() : receipt.auditId(), receipt.auditId());
    }

    private void audit(Grant grant, UUID id, UUID correlation) {
        var scope = grant.key().scope();
        audit.record(new ExecutionAudit.Fact(id,
                new ExecutionAudit.Scope(scope.installationId(), scope.organizationId()), grant.actor(),
                ExecutionAudit.Purpose.OPERATIONS, ExecutionAudit.Resource.MATERIAL, grant.key().revision(),
                ExecutionAudit.Operation.ENFORCE_RETENTION, ExecutionAudit.Outcome.APPLIED, correlation,
                grant.temporaryPolicy(), grant.auditUntil()));
    }
}
