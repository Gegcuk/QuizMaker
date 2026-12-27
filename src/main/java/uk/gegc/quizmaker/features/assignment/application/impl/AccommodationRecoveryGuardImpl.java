package uk.gegc.quizmaker.features.assignment.application.impl;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRecoveryGuard;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl.Window;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionAuthority;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.Scope;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.PERSISTENCE_UNAVAILABLE;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

@Component
public final class AccommodationRecoveryGuardImpl implements AccommodationRecoveryGuard {
    private final AssignmentPublicationRepository publications;
    private final AccommodationRetentionRepository store;
    private final Optional<AccommodationRetentionAuthority> authority;
    private final Optional<AccommodationRestoreControl> restore;
    private final boolean managed;

    public AccommodationRecoveryGuardImpl(AssignmentPublicationRepository publications, AccommodationRetentionRepository store,
            List<AccommodationRetentionAuthority> authorities, List<AccommodationRestoreControl> controls,
            @Value("${quizmaker.assignments.accommodation-retention-managed:false}") boolean required) {
        this.publications = publications;
        this.store = store;
        // A primary adapter cannot override a second authority or independent journal.
        authority = authorities.size() == 1 ? Optional.of(authorities.get(0)) : Optional.empty();
        restore = controls.size() == 1 ? Optional.of(controls.get(0)) : Optional.empty();
        managed = required || !authorities.isEmpty() || !controls.isEmpty();
    }

    @Override public void requireAccess(UUID assignmentId) {
        if (managed) requireAccess(publications.headForStart(assignmentId)
                .orElseThrow(() -> new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE)));
    }

    @Override public void requireAccess(Head head) {
        if (!managed) return;
        try {
            requireReady(head, authority.orElseThrow().requireAccess(head));
        } catch (RuntimeException failure) {
            throw new AssignmentPublicationException(PERSISTENCE_UNAVAILABLE);
        }
    }

    @Override public void requireReady(Head head, Scope scope) {
        window(head, scope).ifPresent(w -> require(store.checkpoint(w.restoreId(), head.assignmentId())
                .filter(c -> c.verified() && c.position() == w.changes() && w.binding().equals(c.binding()))
                .isPresent(), PERSISTENCE_UNAVAILABLE));
    }

    @Override public Optional<Window> window(Head head, Scope scope) {
        require(scope != null && scope.installationId() != null && head.assignmentId().equals(scope.assignmentId())
                && Objects.equals(head.scope().organizationId(), scope.organizationId()), PERSISTENCE_UNAVAILABLE);
        return restore.orElseThrow().lockWindow(head).map(w -> {
            require(scope.equals(w.scope()) && w.restoreId() != null && w.snapshotId() != null && w.lineageId() != null
                    && w.evidenceId() != null && w.changes() >= 0, PERSISTENCE_UNAVAILABLE);
            return w;
        });
    }
}
