package uk.gegc.quizmaker.features.assignment.domain.model;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.AudienceKind;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Scope;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

public final class AssignmentAdministration {
    private AssignmentAdministration() { }

    public enum Operation { DELEGATE, REVOKE, TRANSFER }
    public enum Source { DELEGATED, RETAINED, INDEPENDENT_ASSIGNMENT, INHERITED_ORGANIZATION }
    public enum PrincipalKind { USER, GROUP, ROLE }
    public enum PageSource { LOCAL, INDEPENDENT }

    public record Command(UUID assignmentId, long expectedVersion, UUID commandId) {
        @Override public String toString() { return "AssignmentManagementCommand[redacted]"; }
    }

    public record Acknowledgement(UUID ownerId, long version, UUID grantId) {
        @Override public String toString() { return "AssignmentManagementAcknowledgement[version=" + version + "]"; }
    }

    public record Receipt(Operation operation, String fingerprint, Acknowledgement acknowledgement) {
        @Override public String toString() { return "AssignmentManagementReceipt[operation=" + operation + "]"; }
    }

    public record FormerOwnerAccess(UUID ownerId, boolean retainDraft, boolean retainPublish) {
        @Override public String toString() { return "FormerAssignmentOwnerAccess[redacted]"; }
    }

    public record Grant(UUID id, UUID userId, PermissionName permission, Source source) {
        public AccessEntry entry() {
            return new AccessEntry(id, userId, PrincipalKind.USER, Set.of(permission), source);
        }
        @Override public String toString() { return "AssignmentManagementGrant[source=" + source + "]"; }
    }

    public record AccessEntry(UUID id, UUID principalId, PrincipalKind kind, Set<PermissionName> permissions, Source source) {
        public AccessEntry { permissions = Set.copyOf(permissions); }
        @Override public String toString() { return "AssignmentAccessEntry[source=" + source + "]"; }
    }

    public record Cursor(UUID assignmentId, long version, PageSource source, UUID afterId) {
        @Override public String toString() { return "AssignmentAccessCursor[redacted]"; }
    }

    public record Participation(AudienceKind audience, boolean guestsAllowed) { }

    public record AccessPage(UUID ownerId, Scope scope, long version, Set<PermissionName> ownerPermissions,
                             Participation participation, List<AccessEntry> entries, Cursor next) {
        public AccessPage {
            ownerPermissions = Set.copyOf(ownerPermissions);
            entries = List.copyOf(entries);
        }
        @Override public String toString() { return "AssignmentAccessPage[version=" + version + "]"; }
    }
}
