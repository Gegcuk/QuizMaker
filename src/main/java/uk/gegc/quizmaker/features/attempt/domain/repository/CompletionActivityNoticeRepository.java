package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface CompletionActivityNoticeRepository {
    UUID issue(UUID publication, UUID participant, Instant at);
    /** Locks the participant's issued notice until the owning start transaction completes. */
    Optional<UUID> lockIssuedNotice(UUID publication, UUID participant);
    void bind(UUID attempt, UUID notice);
    boolean bound(UUID attempt, UUID notice);
}
