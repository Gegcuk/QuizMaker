package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Step;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Attempt lifecycle lock serializes writers. The immutable step sequence is the progress authority. */
public interface SectionProgressRepository {
    Optional<Step> latest(UUID attemptId);
    Optional<Step> byVersion(UUID attemptId, long version);
    Optional<Step> byCommand(UUID attemptId, UUID commandId);
    List<Step> history(UUID attemptId, int limit);
    void append(Step step);
}
