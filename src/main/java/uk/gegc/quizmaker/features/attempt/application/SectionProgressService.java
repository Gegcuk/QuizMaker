package uk.gegc.quizmaker.features.attempt.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.form.StructuredFormLayout;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerOrderingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Acknowledgement;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.ClockActivation;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;
import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;

public interface SectionProgressService {
    /** A fresh structured start calls this after writing its binding, within the same writable RC transaction. */
    void initializeTiming(UUID attemptId);

    View read(UUID attemptId);
    Result submit(Submission command);
    Result continueSection(Continuation command);

    /** Internal only. The clock owner supplies the authoritative deadline and stable event identity. */
    Result applyExpiry(Due event);

    /** The existing expiry worker calls this with trusted section binding and the attempt write lock held. */
    Optional<Result> expireDue(AttemptAccessService.Access captured, Instant observedAt);

    /** Called in the authorized attempt submission receipt transaction with the attempt root locked. */
    Acknowledgement finish(AttemptAccessService.Access captured, AttemptSubmissionService.Command command,
                           UUID commandId, Instant receivedAt);

    /** The replay still needs the committed terminal section transition under the same lock. */
    void verifyFinishReplay(AttemptAccessService.Access captured, AttemptSubmissionService.Command command, UUID commandId);

    /** Called under the attempt lock. Empty means valid terminal work is not yet due on this clock. */
    Optional<Acknowledgement> finishExpired(AttemptAccessService.Access captured, UUID requestId, Instant observedAt);

    /** Authorized timing gate for a future delivery caller before projecting any items. */
    DeliveryEligibility checkDeliveryTiming(UUID attemptId);

    /** Internal metadata only, for a caller holding the attempt write lock and current READ authority. */
    NavigationState navigationState(AttemptAccessService.Access captured, Instant receivedAt);

    /** Current delivery metadata under the caller's locked VIEW evidence. This does not advance clocks or sections. */
    DeliveryState deliveryState(AttemptAccessService.Access captured);

    /**
     * Internal item gate. Use the server time captured at command entry, before waiting for locks.
     * The caller holds the attempt write lock through any later mutation.
     */
    void requireWritableItem(UUID attemptId, UUID formItemId, Instant receivedAt);

    /** Reads the section window at receipt time within an authorized answer or diagnostic transaction. */
    NavigationState answerNavigation(AttemptAccessService.Access captured, Instant receivedAt);

    enum Action { SUBMIT_SECTION, CONTINUE_SECTION, FINISH_QUIZ }
    record Submission(UUID attemptId, UUID sectionId, long expectedVersion, boolean completionConfirmed, Key key) {}
    record Continuation(UUID attemptId, long expectedVersion, Key key) {}
    record Due(UUID attemptId, UUID sectionId, long expectedVersion, UUID eventId, Instant deadline) {}
    enum ClockStatus { SCHEDULED, BREAK, RUNNING, EXPIRED }
    record TimingView(ClockStatus status, Instant serverTime, Instant startsAt, Instant effectiveDeadline,
                      Instant breakEndsAt) {}
    record DeliveryEligibility(boolean permitted, UUID clockEventId) {}
    record NavigationState(StructuredFormLayout layout, NavigationPolicy policy, DeliveryMode delivery,
                           int closedCount, UUID activeSectionId, boolean attemptOpen, boolean activeSectionOpen,
                           AnswerOrderingPolicy answerOrdering) {}
    record DeliveryState(NavigationState navigation, long sectionVersion, Phase phase, TimingView timing,
                         AttemptTiming overallTiming, Instant observedAt) {}
    record View(UUID attemptId, long sectionVersion, Phase phase, UUID activeSectionId, List<Action> allowedActions,
                TimingView sectionTiming) {
        public View { allowedActions = List.copyOf(allowedActions); }
    }
    record ClockHandoff(UUID sectionId, Instant previousEffectiveClosure, ClockActivation activation,
                        Duration maximumBreak, Duration duration) {}
    record Result(UUID attemptId, UUID sectionId, long sectionVersion, Phase phase, UUID commandId, boolean replayed,
                  ClockHandoff clockHandoff, UUID terminalRequestId) {}
}
