package uk.gegc.quizmaker.features.result.domain.model.release;

import java.util.UUID;

public final class ManualRelease {
    private ManualRelease() { }

    public record Assignment(UUID id, UUID versionId, UUID organizationId, UUID quizRevisionId) {
        @Override public String toString() { return "ManualReleaseAssignment[redacted]"; }
    }

    public record Receipt(UUID actorId, UUID commandId, UUID submissionId, UUID resultId, UUID releaseId,
                          UUID assignmentVersionId, UUID configurationId, String configurationHash) {
        @Override public String toString() { return "ManualReleaseReceipt[redacted]"; }
    }
}
