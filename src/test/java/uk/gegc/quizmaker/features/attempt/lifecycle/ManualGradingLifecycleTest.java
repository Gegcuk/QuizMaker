package uk.gegc.quizmaker.features.attempt.lifecycle;

import java.time.Instant;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.AnswerCollection;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle.Execution;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleException;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleState;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.ManualGradingLifecycle.*;

class ManualGradingLifecycleTest {
    private static final Instant START = Instant.parse("2026-12-04T10:00:00Z");
    private static final UUID FIRST_RESULT = new UUID(0, 1);
    private static final UUID CORRECTED_RESULT = new UUID(0, 2);
    private static final UUID CORRECTION = new UUID(0, 3);
    private static final UUID OTHER_CORRECTION = new UUID(0, 4);
    private static final UUID LATER_RESULT = new UUID(0, 5);
    private static final SubmissionRef SUBMISSION = new SubmissionRef(new UUID(0, 6), new UUID(0, 7));
    private static final SubmissionRef OTHER_ATTEMPT = new SubmissionRef(new UUID(0, 8), new UUID(0, 9));
    private static final SubmissionRef OTHER_SUBMISSION = new SubmissionRef(SUBMISSION.attemptId(), new UUID(0, 10));
    private static final LifecycleState SUBMITTED = lifecycle(SUBMISSION.attemptId(), Execution.SUBMITTED,
            AnswerCollection.COMPLETE);

    private static final ResultEvidence FIRST = new ResultEvidence(SUBMISSION, FIRST_RESULT, null, null);
    private static final CorrectionEvidence ACCEPTED = new CorrectionEvidence(SUBMISSION, CORRECTION, FIRST_RESULT);
    private static final ResultEvidence SUPERSEDING =
            new ResultEvidence(SUBMISSION, CORRECTED_RESULT, FIRST_RESULT, CORRECTION);

    @Test
    void submittedWorkWaitsForAllManualDecisionsAndCorrectionKeepsItsPredecessorUntilSuperseded() {
        State initial = state(Phase.NOT_STARTED);
        State pending = allow(initial, Event.BEGIN, context(Work.MANUAL_PENDING, null), Change.MANUAL_WORK_OPENED);
        assertEquals(state(Phase.PENDING_MANUAL), pending);

        assertDenied(pending, Event.FINALIZE, context(Work.MANUAL_PENDING, FIRST), Reason.GRADING_INCOMPLETE);
        assertDenied(pending, Event.ACCEPT_CORRECTION, context(Work.MANUAL_PENDING, ACCEPTED),
                Reason.INVALID_TRANSITION);

        State first = allow(pending, Event.FINALIZE, context(Work.MANUAL_COMPLETE, FIRST),
                Change.FIRST_RESULT_FINALIZED);
        assertEquals(state(Phase.GRADED), first);

        State correcting = allow(first, Event.ACCEPT_CORRECTION, context(Work.MANUAL_COMPLETE, ACCEPTED),
                Change.CORRECTION_PENDING);
        assertEquals(state(Phase.CORRECTION_PENDING), correcting);

        State corrected = allow(correcting, Event.APPLY_CORRECTION, context(Work.MANUAL_COMPLETE, SUPERSEDING),
                Change.RESULT_SUPERSEDED);
        assertEquals(new State(VERSION, SUBMISSION, Phase.GRADED, CORRECTED_RESULT, null), corrected);
        assertEquals(FIRST_RESULT, first.currentResultId());
        assertEquals(FIRST_RESULT, correcting.currentResultId());
        assertDenied(corrected, Event.ACCEPT_CORRECTION, context(Work.MANUAL_COMPLETE, ACCEPTED), Reason.STALE_RESULT);

        CorrectionEvidence nextCorrection = new CorrectionEvidence(SUBMISSION, OTHER_CORRECTION, CORRECTED_RESULT);
        State nextPending = allow(corrected, Event.ACCEPT_CORRECTION, context(Work.MANUAL_COMPLETE, nextCorrection),
                Change.CORRECTION_PENDING);
        ResultEvidence nextResult = new ResultEvidence(SUBMISSION, LATER_RESULT, CORRECTED_RESULT, OTHER_CORRECTION);
        State afterNext = allow(nextPending, Event.APPLY_CORRECTION, context(Work.MANUAL_COMPLETE, nextResult),
                Change.RESULT_SUPERSEDED);
        assertEquals(new State(VERSION, SUBMISSION, Phase.GRADED, LATER_RESULT, null), afterNext);
    }

    @ParameterizedTest
    @CsvSource({
            "NOT_STARTED, BEGIN, MANUAL_WORK_OPENED",
            "NOT_STARTED, FINALIZE, DENIED",
            "NOT_STARTED, ACCEPT_CORRECTION, DENIED",
            "NOT_STARTED, APPLY_CORRECTION, DENIED",
            "PENDING_MANUAL, BEGIN, DENIED",
            "PENDING_MANUAL, FINALIZE, FIRST_RESULT_FINALIZED",
            "PENDING_MANUAL, ACCEPT_CORRECTION, DENIED",
            "PENDING_MANUAL, APPLY_CORRECTION, DENIED",
            "GRADED, BEGIN, DENIED",
            "GRADED, FINALIZE, DENIED",
            "GRADED, ACCEPT_CORRECTION, CORRECTION_PENDING",
            "GRADED, APPLY_CORRECTION, DENIED",
            "CORRECTION_PENDING, BEGIN, DENIED",
            "CORRECTION_PENDING, FINALIZE, DENIED",
            "CORRECTION_PENDING, ACCEPT_CORRECTION, DENIED",
            "CORRECTION_PENDING, APPLY_CORRECTION, RESULT_SUPERSEDED"
    })
    void everyV1PhaseAndEventHasOneOutcome(Phase phase, Event event, String expected) {
        Decision decision = evaluate(state(phase), event, validContext(event));
        if (expected.equals("DENIED")) {
            assertEquals(new Denied(Reason.INVALID_TRANSITION), decision);
        } else {
            assertEquals(Change.valueOf(expected), assertInstanceOf(Allowed.class, decision).change());
        }
    }

    @ParameterizedTest
    @EnumSource(Event.class)
    void automaticOnlySubmissionRemainsOutsideManualGrading(Event event) {
        assertDenied(state(Phase.NOT_STARTED), event,
                context(Work.AUTOMATIC_ONLY, validContext(event).evidence()), Reason.AUTOMATIC_ONLY);
    }

    @ParameterizedTest
    @CsvSource({"CREATED, NOT_STARTED", "IN_PROGRESS, NOT_STARTED", "IN_PROGRESS, IN_PROGRESS"})
    void manualGradingRequiresClosedAnswerCollection(Execution execution, AnswerCollection answers) {
        Context beforeSubmission = new Context(lifecycle(SUBMISSION.attemptId(), execution, answers),
                SUBMISSION, Work.MANUAL_PENDING, null);
        assertDenied(state(Phase.NOT_STARTED), Event.BEGIN, beforeSubmission, Reason.SUBMISSION_REQUIRED);
    }

    @ParameterizedTest
    @CsvSource({
            "NOT_STARTED, BEGIN",
            "PENDING_MANUAL, FINALIZE",
            "GRADED, ACCEPT_CORRECTION",
            "CORRECTION_PENDING, APPLY_CORRECTION"
    })
    void anotherAttemptsLifecycleCannotAuthorizeAnyGradingTransition(Phase phase, Event event) {
        State grading = state(phase);
        Context matching = validContext(event);
        LifecycleState ownInProgress = lifecycle(SUBMISSION.attemptId(), Execution.IN_PROGRESS,
                AnswerCollection.IN_PROGRESS);
        LifecycleState foreignSubmitted = lifecycle(OTHER_ATTEMPT.attemptId(), Execution.SUBMITTED,
                AnswerCollection.COMPLETE);
        LifecycleState foreignInProgress = lifecycle(OTHER_ATTEMPT.attemptId(), Execution.IN_PROGRESS,
                AnswerCollection.IN_PROGRESS);

        assertDenied(grading, event, withLifecycle(matching, ownInProgress), Reason.SUBMISSION_REQUIRED);
        assertDenied(grading, event, withLifecycle(matching, foreignSubmitted), Reason.WRONG_SUBMISSION);
        assertDenied(grading, event, withLifecycle(matching, foreignInProgress), Reason.WRONG_SUBMISSION);
        assertInstanceOf(Allowed.class, evaluate(grading, event, matching));
    }

    @ParameterizedTest
    @MethodSource("invalidEvidence")
    void missingStaleAndForeignEvidenceCannotChangeTheGrade(Phase phase, Event event, Work work,
                                                            Evidence evidence, Reason reason) {
        assertDenied(state(phase), event, context(work, evidence), reason);
    }

    private static Stream<Arguments> invalidEvidence() {
        return Stream.of(
                Arguments.of(Phase.NOT_STARTED, Event.BEGIN, Work.MANUAL_COMPLETE, null, Reason.INVALID_EVIDENCE),
                Arguments.of(Phase.NOT_STARTED, Event.BEGIN, Work.MANUAL_PENDING, FIRST, Reason.INVALID_EVIDENCE),
                Arguments.of(Phase.PENDING_MANUAL, Event.FINALIZE, Work.MANUAL_COMPLETE, null, Reason.INVALID_EVIDENCE),
                Arguments.of(Phase.PENDING_MANUAL, Event.FINALIZE, Work.MANUAL_COMPLETE, SUPERSEDING,
                        Reason.INVALID_EVIDENCE),
                Arguments.of(Phase.PENDING_MANUAL, Event.FINALIZE, Work.MANUAL_COMPLETE,
                        new ResultEvidence(OTHER_ATTEMPT, FIRST_RESULT, null, null), Reason.WRONG_SUBMISSION),
                Arguments.of(Phase.GRADED, Event.ACCEPT_CORRECTION, Work.MANUAL_PENDING, ACCEPTED,
                        Reason.GRADING_INCOMPLETE),
                Arguments.of(Phase.GRADED, Event.ACCEPT_CORRECTION, Work.MANUAL_COMPLETE,
                        new CorrectionEvidence(SUBMISSION, null, FIRST_RESULT), Reason.INVALID_EVIDENCE),
                Arguments.of(Phase.GRADED, Event.ACCEPT_CORRECTION, Work.MANUAL_COMPLETE,
                        new CorrectionEvidence(OTHER_SUBMISSION, CORRECTION, FIRST_RESULT), Reason.WRONG_SUBMISSION),
                Arguments.of(Phase.GRADED, Event.ACCEPT_CORRECTION, Work.MANUAL_COMPLETE,
                        new CorrectionEvidence(SUBMISSION, CORRECTION, CORRECTED_RESULT), Reason.STALE_RESULT),
                Arguments.of(Phase.CORRECTION_PENDING, Event.APPLY_CORRECTION, Work.MANUAL_PENDING, SUPERSEDING,
                        Reason.GRADING_INCOMPLETE),
                Arguments.of(Phase.CORRECTION_PENDING, Event.APPLY_CORRECTION, Work.MANUAL_COMPLETE, FIRST,
                        Reason.INVALID_EVIDENCE),
                Arguments.of(Phase.CORRECTION_PENDING, Event.APPLY_CORRECTION, Work.MANUAL_COMPLETE,
                        new ResultEvidence(SUBMISSION, FIRST_RESULT, FIRST_RESULT, CORRECTION), Reason.INVALID_EVIDENCE),
                Arguments.of(Phase.CORRECTION_PENDING, Event.APPLY_CORRECTION, Work.MANUAL_COMPLETE,
                        new ResultEvidence(OTHER_ATTEMPT, CORRECTED_RESULT, FIRST_RESULT, CORRECTION),
                        Reason.WRONG_SUBMISSION),
                Arguments.of(Phase.CORRECTION_PENDING, Event.APPLY_CORRECTION, Work.MANUAL_COMPLETE,
                        new ResultEvidence(SUBMISSION, CORRECTED_RESULT, LATER_RESULT, CORRECTION), Reason.STALE_RESULT),
                Arguments.of(Phase.CORRECTION_PENDING, Event.APPLY_CORRECTION, Work.MANUAL_COMPLETE,
                        new ResultEvidence(SUBMISSION, CORRECTED_RESULT, FIRST_RESULT, OTHER_CORRECTION),
                        Reason.WRONG_CORRECTION));
    }

    @ParameterizedTest
    @MethodSource("contradictoryStates")
    void invalidStatesDenyBeforeUsingEvidence(State state) {
        assertDenied(state, Event.FINALIZE, validContext(Event.FINALIZE), Reason.CONTRADICTORY_STATE);
    }

    private static Stream<State> contradictoryStates() {
        return Stream.of(
                new State(VERSION, SUBMISSION, null, null, null),
                new State(VERSION, SUBMISSION, Phase.NOT_STARTED, FIRST_RESULT, null),
                new State(VERSION, SUBMISSION, Phase.PENDING_MANUAL, null, CORRECTION),
                new State(VERSION, SUBMISSION, Phase.GRADED, null, null),
                new State(VERSION, SUBMISSION, Phase.GRADED, FIRST_RESULT, CORRECTION),
                new State(VERSION, SUBMISSION, Phase.CORRECTION_PENDING, null, CORRECTION),
                new State(VERSION, SUBMISSION, Phase.CORRECTION_PENDING, FIRST_RESULT, null));
    }

    @Test
    void missingInputsAndMismatchedSubmissionContextFailClosed() {
        State initial = state(Phase.NOT_STARTED);
        Context begin = validContext(Event.BEGIN);
        assertDenied(null, Event.BEGIN, begin, Reason.INVALID_INPUT);
        assertDenied(initial, null, begin, Reason.INVALID_INPUT);
        assertDenied(initial, Event.BEGIN, null, Reason.INVALID_INPUT);
        assertDenied(initial, Event.BEGIN, new Context(null, SUBMISSION, Work.MANUAL_PENDING, null),
                Reason.INVALID_INPUT);
        assertDenied(initial, Event.BEGIN, new Context(SUBMITTED, SUBMISSION, null, null), Reason.INVALID_INPUT);
        assertDenied(initial, Event.BEGIN, new Context(SUBMITTED, null, Work.MANUAL_PENDING, null), Reason.INVALID_INPUT);
        assertDenied(initial, Event.BEGIN, new Context(SUBMITTED, OTHER_SUBMISSION, Work.MANUAL_PENDING, null),
                Reason.WRONG_SUBMISSION);
        State incompleteBinding = new State(VERSION, new SubmissionRef(SUBMISSION.attemptId(), null),
                Phase.NOT_STARTED, null, null);
        assertDenied(incompleteBinding, Event.BEGIN, begin, Reason.INVALID_INPUT);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 2, Integer.MAX_VALUE})
    void unsupportedVersionNeverUsesV1Rules(int version) {
        assertDenied(new State(version, SUBMISSION, Phase.NOT_STARTED, null, null),
                Event.BEGIN, validContext(Event.BEGIN), Reason.UNSUPPORTED_VERSION);
        assertEquals(LifecycleException.Reason.UNSUPPORTED_VERSION, assertThrows(LifecycleException.class,
                () -> parseValue(version, Event.class, "BEGIN")).reason());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"UNKNOWN_VALUE", "pending_manual", " BEGIN", "SUBMIT", "PRIVATE_INPUT"})
    void unknownPhaseEventAndWorkNamesFailWithBoundedDiagnostics(String value) {
        LifecycleException.Reason expected = value == null ? LifecycleException.Reason.INVALID_INPUT
                : LifecycleException.Reason.UNKNOWN_VALUE;
        assertParseFailure(Phase.class, value, expected);
        assertParseFailure(Event.class, value, expected);
        assertParseFailure(Work.class, value, expected);
    }

    @Test
    void supportedWordsRoundTripOnlyInTheManualGradingVocabulary() {
        verifyRoundTrip(Phase.class);
        verifyRoundTrip(Event.class);
        verifyRoundTrip(Work.class);
        assertParseFailure(AttemptLifecycle.Event.class, "SUBMIT", LifecycleException.Reason.INVALID_INPUT);
    }

    @Test
    void evidenceAndOutcomesDoNotRenderResourceIdentities() {
        Context context = validContext(Event.APPLY_CORRECTION);
        Decision allowed = evaluate(state(Phase.CORRECTION_PENDING), Event.APPLY_CORRECTION, context);
        assertInstanceOf(Allowed.class, allowed);
        assertFalse(context.toString().contains(SUBMISSION.attemptId().toString()));
        assertFalse(context.toString().contains(SUBMISSION.submissionId().toString()));
        assertFalse(ACCEPTED.toString().contains(CORRECTION.toString()));
        assertFalse(allowed.toString().contains(CORRECTED_RESULT.toString()));
    }

    private static State state(Phase phase) {
        return switch (phase) {
            case NOT_STARTED, PENDING_MANUAL -> new State(VERSION, SUBMISSION, phase, null, null);
            case GRADED -> new State(VERSION, SUBMISSION, phase, FIRST_RESULT, null);
            case CORRECTION_PENDING -> new State(VERSION, SUBMISSION, phase, FIRST_RESULT, CORRECTION);
        };
    }

    private static Context validContext(Event event) {
        return switch (event) {
            case BEGIN -> context(Work.MANUAL_PENDING, null);
            case FINALIZE -> context(Work.MANUAL_COMPLETE, FIRST);
            case ACCEPT_CORRECTION -> context(Work.MANUAL_COMPLETE, ACCEPTED);
            case APPLY_CORRECTION -> context(Work.MANUAL_COMPLETE, SUPERSEDING);
        };
    }

    private static Context context(Work work, Evidence evidence) {
        return new Context(SUBMITTED, SUBMISSION, work, evidence);
    }

    private static Context withLifecycle(Context context, LifecycleState lifecycle) {
        return new Context(lifecycle, context.submission(), context.work(), context.evidence());
    }

    private static LifecycleState lifecycle(UUID attemptId, Execution execution, AnswerCollection answers) {
        LifecycleState created = LifecycleState.initial(attemptId, START);
        if (execution == Execution.CREATED) {
            return created;
        }
        LifecycleState started = created.advance(
                new AttemptLifecycle.State(AttemptLifecycle.VERSION, Execution.IN_PROGRESS, AnswerCollection.NOT_STARTED),
                START.plusSeconds(1));
        if (execution == Execution.IN_PROGRESS && answers == AnswerCollection.NOT_STARTED) {
            return started;
        }
        return started.advance(new AttemptLifecycle.State(AttemptLifecycle.VERSION, execution, answers),
                START.plusSeconds(2));
    }

    private static State allow(State state, Event event, Context context, Change change) {
        Allowed allowed = assertInstanceOf(Allowed.class, evaluate(state, event, context));
        assertEquals(change, allowed.change());
        return allowed.state();
    }

    private static void assertDenied(State state, Event event, Context context, Reason reason) {
        assertEquals(new Denied(reason), evaluate(state, event, context));
    }

    private static <E extends Enum<E>> void assertParseFailure(Class<E> type, String value,
                                                              LifecycleException.Reason expected) {
        LifecycleException error = assertThrows(LifecycleException.class, () -> parseValue(VERSION, type, value));
        assertEquals(expected, error.reason());
        if (value != null && value.startsWith("PRIVATE")) {
            assertFalse(error.getMessage().contains(value));
        }
    }

    private static <E extends Enum<E>> void verifyRoundTrip(Class<E> type) {
        for (E value : type.getEnumConstants()) {
            assertEquals(value, assertDoesNotThrow(() -> parseValue(VERSION, type, value.name())));
        }
    }
}
