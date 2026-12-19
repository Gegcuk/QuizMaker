package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.time.Instant;
import java.util.UUID;

public interface CompletionActivityNoticeRepository {
    UUID issue(UUID publication, UUID participant, Instant at);
    boolean presented(UUID publication, UUID participant, UUID notice);
    void bind(UUID attempt, UUID notice);
    boolean bound(UUID attempt, UUID notice);
}
