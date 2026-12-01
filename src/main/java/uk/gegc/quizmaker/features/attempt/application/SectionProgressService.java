package uk.gegc.quizmaker.features.attempt.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.ClockActivation;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;

public interface SectionProgressService {
    View read(UUID attemptId);
    Result submit(Submission command);
    Result continueSection(Continuation command);

    /** Internal only. The clock owner supplies the authoritative deadline and stable event identity. */
    Result applyExpiry(Due event);

    /** Internal item gate. The caller holds the attempt write lock through any later mutation. */
    void requireWritableItem(UUID attemptId, UUID formItemId);

    enum Action { SUBMIT_SECTION, CONTINUE_SECTION }
    record Submission(UUID attemptId, UUID sectionId, long expectedVersion, boolean completionConfirmed, Key key) {}
    record Continuation(UUID attemptId, long expectedVersion, Key key) {}
    record Due(UUID attemptId, UUID sectionId, long expectedVersion, UUID eventId, Instant deadline) {}
    record View(UUID attemptId, long sectionVersion, Phase phase, UUID activeSectionId, List<Action> allowedActions) {
        public View { allowedActions = List.copyOf(allowedActions); }
    }
    record ClockHandoff(UUID sectionId, Instant previousEffectiveClosure, ClockActivation activation,
                        Duration maximumBreak, Duration duration) {}
    record Result(UUID attemptId, UUID sectionId, long sectionVersion, Phase phase, UUID commandId, boolean replayed,
                  ClockHandoff clockHandoff, UUID terminalRequestId) {}
}
