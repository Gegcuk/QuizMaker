package uk.gegc.quizmaker.features.attempt.application.impl;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.application.OfflineRestoreControl;
import uk.gegc.quizmaker.features.attempt.application.OfflineRestoreControl.Window;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionAuthority;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract;
import uk.gegc.quizmaker.features.attempt.infra.repository.JdbcOfflineRetentionRepository;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.require;

@Component
public class OfflineRetentionGuard {
    private final JdbcOfflineRetentionRepository store;
    private final Optional<OfflineRetentionAuthority> authority;
    private final Optional<OfflineRestoreControl> control;
    private final boolean managed;

    public OfflineRetentionGuard(JdbcOfflineRetentionRepository store, Optional<OfflineRetentionAuthority> authority,
            Optional<OfflineRestoreControl> control,
            @Value("${quizmaker.attempts.offline-retention-managed:false}") boolean required) {
        this.store = store;
        this.authority = authority;
        this.control = control;
        managed = required || authority.isPresent() || control.isPresent();
    }

    Optional<Window> window(UUID attempt, UUID subject) {
        if (!managed) return Optional.empty();
        require(authority.isPresent() && control.isPresent(), UNAVAILABLE);
        return control.orElseThrow().lockWindow(attempt, subject).map(window -> {
            require(window.scope() != null && attempt.equals(window.scope().attemptId())
                    && subject.equals(window.scope().subjectId()) && window.scope().installationId() != null
                    && window.restoreId() != null && window.snapshotId() != null && window.lineageId() != null
                    && window.evidenceId() != null && window.changes() >= 0, UNAVAILABLE);
            validateOperations(window);
            return window;
        });
    }

    void requireReady(UUID attempt, UUID subject) {
        var window = window(attempt, subject);
        if (window.isEmpty()) return;
        var active = window.orElseThrow();
        require(store.checkpoint(active.restoreId(), attempt)
                .filter(checkpoint -> binding(active).equals(checkpoint.binding())
                        && checkpoint.position() == finish(active)).isPresent(), UNAVAILABLE);
    }

    void requireParticipantAccess(UUID attempt, UUID subject) {
        requireReady(attempt, subject);
        if (managed) require(authority.orElseThrow().participantAccessAllowed(attempt, subject), UNAVAILABLE);
    }

    static String binding(Window window) {
        var operations = window.operations();
        return String.join("/", window.snapshotId().toString(), window.lineageId().toString(),
                window.evidenceId().toString(), window.scope().installationId().toString(),
                window.scope().subjectId().toString(), Long.toString(window.changes()),
                operations.evidenceId().toString(), Long.toString(operations.lastSequence()),
                operations.issuance().map(issuance -> issuance.packageId().toString()).orElse("unissued"),
                Long.toString(operations.retainedEvents()));
    }

    static long finish(Window window) {
        return window.changes() + window.operations().lastSequence() + window.operations().retainedEvents() + 1;
    }

    private static void validateOperations(Window window) {
        var operations = window.operations();
        require(operations != null && operations.evidenceId() != null && operations.issuance() != null
                && operations.lastSequence() >= 0 && operations.lastSequence() < Long.MAX_VALUE - window.changes(),
                UNAVAILABLE);
        require(operations.retainedEvents() >= 0
                && operations.retainedEvents() < Long.MAX_VALUE - window.changes() - operations.lastSequence(), UNAVAILABLE);
        if (operations.issuance().isEmpty()) {
            require(operations.lastSequence() == 0 && operations.retainedEvents() == 0 && window.changes() == 0,
                    UNAVAILABLE);
            return;
        }
        var issuance = operations.issuance().orElseThrow();
        require(issuance.packageId() != null && issuance.commandId() != null && issuance.formId() != null
                && issuance.manifestVersion() == OfflinePackageContract.VERSION
                && precise(issuance.issuedAt()) && precise(issuance.expiresAt())
                && issuance.issuedAt().isBefore(issuance.expiresAt())
                && Duration.between(issuance.issuedAt(), issuance.expiresAt()).compareTo(Duration.ofDays(7)) <= 0,
                UNAVAILABLE);
    }

    private static boolean precise(Instant instant) {
        return instant != null && instant.getNano() % 1_000 == 0;
    }
}
