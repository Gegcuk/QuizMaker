package uk.gegc.quizmaker.features.assignment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRestoreControl.Window;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionAuthority;
import uk.gegc.quizmaker.features.assignment.application.AccommodationRetentionService.Scope;
import uk.gegc.quizmaker.features.assignment.application.impl.AccommodationRecoveryGuardImpl;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository;
import uk.gegc.quizmaker.features.assignment.domain.repository.AccommodationRetentionRepository.Checkpoint;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AccommodationRecoveryGuardTest {
    private final AssignmentPublicationRepository assignments = mock(AssignmentPublicationRepository.class);
    private final AccommodationRetentionRepository store = mock(AccommodationRetentionRepository.class);
    private final AccommodationRetentionAuthority authority = mock(AccommodationRetentionAuthority.class);
    private final AccommodationRestoreControl control = mock(AccommodationRestoreControl.class);
    private final Head head = new Head(UUID.randomUUID(), UUID.randomUUID(),
            new AssignmentContract.Scope(AssignmentContract.ScopeKind.ORGANIZATION, UUID.randomUUID()),
            2, null, UUID.randomUUID(), null);
    private final Scope scope = new Scope(UUID.randomUUID(), head.scope().organizationId(), head.assignmentId());

    @Test void absentIntegrationsPreserveOrdinaryOperationOnlyWhenUnmanaged() {
        var unmanaged = new AccommodationRecoveryGuardImpl(assignments, store, List.of(), List.of(), false);
        unmanaged.requireAccess(head.assignmentId());
        verifyNoInteractions(assignments, store);
        denied(new AccommodationRecoveryGuardImpl(assignments, store, List.of(), List.of(), true));
    }

    @Test void partialOrAmbiguousInstallationsCannotSelectAnAuthorityOrRestoreHistory() {
        when(authority.requireAccess(head)).thenReturn(scope);
        denied(new AccommodationRecoveryGuardImpl(assignments, store, List.of(authority), List.of(), false));
        denied(new AccommodationRecoveryGuardImpl(assignments, store, List.of(), List.of(control), false));
        denied(new AccommodationRecoveryGuardImpl(assignments, store, List.of(authority, authority), List.of(control), false));
        denied(new AccommodationRecoveryGuardImpl(assignments, store, List.of(authority), List.of(control, control), false));
        verifyNoInteractions(store, control);
    }

    @Test void emptyHistoryStillRequiresTheExactVerifiedCheckpointAndCurrentTenant() {
        var guard = new AccommodationRecoveryGuardImpl(assignments, store, List.of(authority), List.of(control), true);
        when(authority.requireAccess(head)).thenReturn(scope);
        var window = new Window(scope, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0);
        when(control.lockWindow(head)).thenReturn(Optional.of(window));
        denied(guard);
        var linkOnlyBinding = String.join("/", scope.installationId().toString(), scope.organizationId().toString(),
                window.snapshotId().toString(), window.lineageId().toString(), window.evidenceId().toString(), "0");
        when(store.checkpoint(window.restoreId(), head.assignmentId()))
                .thenReturn(Optional.of(new Checkpoint(linkOnlyBinding, 0, true)))
                .thenReturn(Optional.of(new Checkpoint(window.binding(), 0, false)))
                .thenReturn(Optional.of(new Checkpoint(window.binding(), 0, true)));
        denied(guard);
        denied(guard);
        guard.requireAccess(head);
        when(authority.requireAccess(head)).thenReturn(new Scope(scope.installationId(), null, scope.assignmentId()));
        denied(guard);
    }

    private void denied(AccommodationRecoveryGuardImpl guard) {
        assertThatThrownBy(() -> guard.requireAccess(head)).isInstanceOf(AssignmentPublicationException.class)
                .hasNoCause().hasMessageNotContaining(head.assignmentId().toString());
    }
}
