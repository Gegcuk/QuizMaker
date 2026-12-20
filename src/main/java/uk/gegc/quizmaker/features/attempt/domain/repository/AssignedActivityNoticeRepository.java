package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Acknowledgement;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface AssignedActivityNoticeRepository {
    record Notice(UUID id, Acknowledgement start) { }

    UUID issue(UUID assignmentVersion, UUID participant, Instant at);

    /** Locks only this version's entrant before any start receipt is reserved. */
    Optional<Notice> lock(UUID assignmentVersion, UUID participant);

    boolean bind(UUID noticeId, Acknowledgement start);
}
