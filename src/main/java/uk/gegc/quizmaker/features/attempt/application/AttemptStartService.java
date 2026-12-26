package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerOrder;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.ContentPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.LegacyPracticeRequest.LaunchContext;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt.Key;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentEligibility.Reference;

import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.ResponseRetention;
import uk.gegc.quizmaker.features.attempt.domain.model.activity.ActivityContract.StartFacts;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AttemptLimitPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AttemptLimitMode;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.NavigationMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DeliveryMode;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Canonical authenticated fixed-form start.
 * <p>V2 composition requires actual READ_COMMITTED; standalone owners set it explicitly.
 * See {@link uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions}
 * for ownership, rejection and JPA caller obligations. Legacy contracts are separate.
 */
public interface AttemptStartService {
    /**
     * Requested configuration is never authority; the server resolves user, access and publication.
     * Only verified current owner/full-editor scope can configure limits; the first committed start
     * captures them for this user/publication context. Later different limits conflict, not reset.
     */
    record Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                   PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder, boolean draftsEnabled, NavigationPolicy navigation, DeliveryMode delivery, QuestionSelection.Configuration selection, AttemptLimitPolicy attemptLimit, TimingPolicy timing, EditableConfiguration editable) {
        public Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                       PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder,
                       boolean draftsEnabled, NavigationPolicy navigation, DeliveryMode delivery,
                       QuestionSelection.Configuration selection, AttemptLimitPolicy attemptLimit, TimingPolicy timing) {
            this(version, quizId, content, publicationVersion, key, preset, context, legacyMode, answerOrder,
                    draftsEnabled, navigation, delivery, selection, attemptLimit, timing, null);
        }
        public Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                       PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder, boolean draftsEnabled,
                       NavigationPolicy navigation, DeliveryMode delivery, QuestionSelection.Configuration selection, AttemptLimitPolicy attemptLimit) {
            this(version, quizId, content, publicationVersion, key, preset, context, legacyMode, answerOrder, draftsEnabled,
                    navigation, delivery, selection, attemptLimit, new TimingPolicy(TimingMode.NONE));
        }
        public Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                       PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder, boolean draftsEnabled,
                       NavigationPolicy navigation, DeliveryMode delivery, QuestionSelection.Configuration selection) {
            this(version, quizId, content, publicationVersion, key, preset, context, legacyMode, answerOrder, draftsEnabled,
                    navigation, delivery, selection, new AttemptLimitPolicy(AttemptLimitMode.UNLIMITED));
        }
        public Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                       PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder,
                       boolean draftsEnabled, NavigationPolicy navigation, DeliveryMode delivery) {
            this(version, quizId, content, publicationVersion, key, preset, context, legacyMode, answerOrder,
                    draftsEnabled, navigation, delivery, QuestionSelection.Configuration.all());
        }
        public Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                       PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder, boolean draftsEnabled, NavigationPolicy navigation) {
            this(version, quizId, content, publicationVersion, key, preset, context, legacyMode, answerOrder, draftsEnabled, navigation, DeliveryMode.ALL_AT_ONCE);
        }
        public Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                       PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder, boolean draftsEnabled) {
            this(version, quizId, content, publicationVersion, key, preset, context, legacyMode, answerOrder, draftsEnabled, new NavigationPolicy(NavigationMode.FREE));
        }
        public Command(int version, UUID quizId, ContentPolicy content, long publicationVersion, Key key,
                       PresetReference preset, LaunchContext context, String legacyMode, AnswerOrder answerOrder) {
            this(version, quizId, content, publicationVersion, key, preset, context, legacyMode, answerOrder, false);
        }
        @Override public String toString() { return "AttemptStartCommand[redacted]"; }
    }

    /** Trusted server selection for the flat editable path. No public start accepts it. */
    record EditableConfiguration(boolean requireAllAnswers) { }

    /** References only. No answer material, role, capability or mutable draft is returned. */
    enum Warning { ASSIGNMENT_CAPACITY_EXCEEDED }

    record Result(UUID attemptId, UUID formId, UUID quizRevisionId, long stateVersion, boolean replayed, Warning warning,
                  boolean sectioned) {
        public Result(UUID attemptId, UUID formId, UUID quizRevisionId, long stateVersion, boolean replayed, Warning warning) {
            this(attemptId, formId, quizRevisionId, stateVersion, replayed, warning, false);
        }
        public Result(UUID attemptId, UUID formId, UUID quizRevisionId, long stateVersion, boolean replayed) {
            this(attemptId, formId, quizRevisionId, stateVersion, replayed, null);
        }
    }

    /**
     * REQUIRED transaction, shared with all writers. When joining an outer transaction, return is
     * provisional until its commit. Retry unknown outcomes with the exact same key and command.
     * Access is rechecked on every call; a new publication invalidates fresh starts on the old
     * reference, but does not reinterpret an already committed receipt. No automatic retry/fallback.
     * Existing callers must use actual READ_COMMITTED; unsupported/unknown isolation and read-only
     * writes fail before identity/domain work. JPA callers flush inputs and refresh stale outputs.
     * Database conflicts retain #599's RETRYABLE / IN_PROGRESS classification.
     */
    Result start(Command command);

    /** Ordinary practice, including a server-prepared sectioned launch. Publication is an exact precondition. */
    Result startPublicPractice(PublicPracticeCommand command, boolean newStartsEnabled);

    record PublicPracticeCommand(UUID quizId, UUID revisionId, long publicationVersion, Key key) {
        @Override public String toString() { return "PublicPracticeStartCommand[redacted]"; }
    }

    /** Internal authenticated start for one exact published assignment. Policy comes from the publication. */
    Result startAssignment(AssignmentCommand command);

    /** Public assigned scenario start. Only the exact scenario assignment variant is eligible. */
    AssignedScenarioStart startAssignedScenario(AssignmentCommand command);

    /** Explicit D38 admission. A pause denies fresh starts but permits authorized exact replay. */
    Result startFormalExam(AssignmentCommand command, boolean newStartsEnabled);

    /** Internal scope for #641. Preview makes no reservation. Discard the offer to decline. */
    ExamTimingOffer previewAccommodatedExam(AssignmentCommand command);

    /** The same key and offer reference recover a committed start after current access checks. */
    AccommodatedExamOutcome startAccommodatedExam(AccommodatedExamCommand command, boolean newStartsEnabled);

    record AccommodatedExamCommand(AssignmentCommand assignment, String offerReference) {
        @Override public String toString() { return "AccommodatedExamCommand[redacted]"; }
    }

    record ExamTiming(Duration nominalDuration, Duration availableAtStart, Instant deadline,
                      boolean cappedByClose) { }

    record ExamTimingOffer(ExamTiming timing, String reference, boolean previousIncreaseEnded) {
        @Override public String toString() { return "ExamTimingOffer[redacted]"; }
    }

    sealed interface AccommodatedExamOutcome permits AccommodatedExamStarted, ExamTimingConfirmationRequired { }

    record AccommodatedExamStarted(Result start, ExamTiming timing) implements AccommodatedExamOutcome { }

    record ExamTimingConfirmationRequired(ExamTimingOffer offer) implements AccommodatedExamOutcome { }

    Result startAssignedCompletionActivity(AssignedActivityCommand command);

    record AssignedActivityCommand(Reference assignment, UUID activityId, UUID noticeId, int noticeVersion, Key key) {
        @Override public String toString() { return "AssignedActivityCommand[redacted]"; }
    }

    record AssignedScenarioStart(Result result, java.time.Instant deadline) { }

    record AssignmentCommand(int version, Reference publication, Key key, UUID riskOfferId) {
        public AssignmentCommand(int version, Reference publication, Key key) {
            this(version, publication, key, null);
        }
        @Override public String toString() { return "AssignmentStartCommand[redacted]"; }
    }

    /** Internal practice start after the caller has presented the matching language preview. */
    Result startTranslated(Command command, PracticeTranslationService.Selection selection);

    /**
     * Internal composition point for a trusted activity-start owner. The owner supplies saved
     * participation requirements by source occurrence and proves notice delivery before invocation.
     * Creates the ungraded binding with the canonical start; it cannot reclassify an existing attempt.
     */
    Result startUngraded(Command command, UngradedConfiguration configuration);

    enum ActivityAdmission { ALLOWED, PAUSED, STALE_PUBLICATION, NOTICE_REQUIRED }

    /** Exact publication and notice references from the trusted start owner. */
    record PublishedActivity(UUID publicationId, UUID noticeId, int noticeVersion, ActivityAdmission admission) {
        @Override public String toString() { return "PublishedActivity[redacted]"; }
    }

    record UngradedConfiguration(ResponseRetention retention, Set<UUID> requiredSourceItems, StartFacts startFacts,
                                 PublishedActivity publication) {
        public UngradedConfiguration(ResponseRetention retention, Set<UUID> requiredSourceItems, StartFacts startFacts) {
            this(retention, requiredSourceItems, startFacts, null);
        }
        public UngradedConfiguration {
            if (requiredSourceItems != null) requiredSourceItems = Set.copyOf(requiredSourceItems);
        }
        @Override public String toString() { return "UngradedStartConfiguration[redacted]"; }
    }
}
