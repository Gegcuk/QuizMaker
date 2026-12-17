package uk.gegc.quizmaker.features.attempt.domain.repository;

import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionTiming;

import java.util.Optional;
import java.util.UUID;

/** Writers hold the attempt lifecycle lock until the timer and its section transition commit. */
public interface SectionTimingRepository {
    Optional<SectionTiming> findOpen(UUID attemptId);
    Optional<SectionTiming> findRetired(UUID attemptId, UUID sectionId);
    void insert(SectionTiming timer);
    void startEarly(SectionTiming scheduled, SectionTiming started);
    void retire(SectionTiming timer);
}
