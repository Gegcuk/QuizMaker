package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Step;

import java.util.Optional;
import java.util.UUID;

/** Attempt lifecycle lock serializes writers. The immutable step sequence is the progress authority. */
public interface SectionProgressRepository {
    Optional<Step> latest(UUID attemptId);
    Optional<Step> byVersion(UUID attemptId, long version);
    Optional<Step> byCommand(UUID attemptId, UUID commandId);
    void append(Step step);
}
