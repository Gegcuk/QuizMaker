package uk.gegc.quizmaker.features.attempt.domain.model.lifecycle;

import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.LifecycleException.require;

/**
 * Pure manual-grading contract. Callers supply current evidence from the submitted attempt and
 * grading/result owners. They own authorization, durable command identity, and atomic writes.
 */
public final class ManualGradingLifecycle {
    public static final int VERSION = 1;

    private ManualGradingLifecycle() {}

    public enum Phase { NOT_STARTED, PENDING_MANUAL, GRADED, CORRECTION_PENDING }
    public enum Event { BEGIN, FINALIZE, ACCEPT_CORRECTION, APPLY_CORRECTION }
    public enum Work { AUTOMATIC_ONLY, MANUAL_PENDING, MANUAL_COMPLETE }
    public enum Change { MANUAL_WORK_OPENED, FIRST_RESULT_FINALIZED, CORRECTION_PENDING, RESULT_SUPERSEDED }
    public enum Reason {
        INVALID_INPUT, UNSUPPORTED_VERSION, CONTRADICTORY_STATE, INVALID_TRANSITION,
        SUBMISSION_REQUIRED, WRONG_SUBMISSION, AUTOMATIC_ONLY, GRADING_INCOMPLETE,
        INVALID_EVIDENCE, STALE_RESULT, WRONG_CORRECTION
    }

    public record SubmissionRef(UUID attemptId, UUID submissionId) {
        private boolean complete() {
            return attemptId != null && submissionId != null;
        }

        @Override public String toString() {
            return "SubmissionRef[redacted]";
        }
    }

    public record State(int version, SubmissionRef submission, Phase phase, UUID currentResultId,
                        UUID pendingCorrectionId) {
        @Override public String toString() {
            return "ManualGradingState[version=" + version + ", phase=" + phase + "]";
        }
    }

    /**
     * The lifecycle state carries the identity of the attempt from which it was read.
     * Work describes the required manual decisions over the bound submission. MANUAL_COMPLETE
     * requires current decisions for all required items, including any correction being applied.
     */
    public record Context(LifecycleState attempt, SubmissionRef submission, Work work, Evidence evidence) {
        @Override public String toString() {
            return "ManualGradingContext[work=" + work + "]";
        }
    }

    public sealed interface Evidence permits ResultEvidence, CorrectionEvidence {}

    /** An exact immutable result ID, with predecessor and cause present only for a correction. */
    public record ResultEvidence(SubmissionRef submission, UUID resultId, UUID predecessorResultId,
                                 UUID correctionId) implements Evidence {
        @Override public String toString() {
            return "ResultEvidence[redacted]";
        }
    }

    /** An accepted immutable grade correction and the current result it was authorized against. */
    public record CorrectionEvidence(SubmissionRef submission, UUID correctionId,
                                     UUID baseResultId) implements Evidence {
        @Override public String toString() {
            return "CorrectionEvidence[redacted]";
        }
    }

    public sealed interface Decision permits Allowed, Denied {}
    public record Allowed(State state, Change change) implements Decision {}
    public record Denied(Reason reason) implements Decision {}

    public static Decision evaluate(State state, Event event, Context context) {
        if (state == null || event == null || context == null) {
            return new Denied(Reason.INVALID_INPUT);
        }
        if (state.version() != VERSION) {
            return new Denied(Reason.UNSUPPORTED_VERSION);
        }
        if (state.submission() == null || !state.submission().complete()
                || context.submission() == null || !context.submission().complete()
                || context.attempt() == null || context.work() == null) {
            return new Denied(Reason.INVALID_INPUT);
        }
        if (!validState(state)) {
            return new Denied(Reason.CONTRADICTORY_STATE);
        }
        if (!state.submission().equals(context.submission())
                || !context.submission().attemptId().equals(context.attempt().attemptId())) {
            return new Denied(Reason.WRONG_SUBMISSION);
        }
        if (context.attempt().state().execution() != AttemptLifecycle.Execution.SUBMITTED) {
            return new Denied(Reason.SUBMISSION_REQUIRED);
        }
        if (context.work() == Work.AUTOMATIC_ONLY) {
            return new Denied(Reason.AUTOMATIC_ONLY);
        }

        return switch (event) {
            case BEGIN -> begin(state, context);
            case FINALIZE -> finalizeFirstResult(state, context);
            case ACCEPT_CORRECTION -> acceptCorrection(state, context);
            case APPLY_CORRECTION -> applyCorrection(state, context);
        };
    }

    private static boolean validState(State state) {
        if (state.phase() == null) {
            return false;
        }
        return switch (state.phase()) {
            case NOT_STARTED, PENDING_MANUAL -> state.currentResultId() == null && state.pendingCorrectionId() == null;
            case GRADED -> state.currentResultId() != null && state.pendingCorrectionId() == null;
            case CORRECTION_PENDING -> state.currentResultId() != null && state.pendingCorrectionId() != null;
        };
    }

    private static Decision begin(State state, Context context) {
        if (state.phase() != Phase.NOT_STARTED) {
            return new Denied(Reason.INVALID_TRANSITION);
        }
        if (context.work() != Work.MANUAL_PENDING || context.evidence() != null) {
            return new Denied(Reason.INVALID_EVIDENCE);
        }
        return advance(state, Phase.PENDING_MANUAL, null, null, Change.MANUAL_WORK_OPENED);
    }

    private static Decision finalizeFirstResult(State state, Context context) {
        if (state.phase() != Phase.PENDING_MANUAL) {
            return new Denied(Reason.INVALID_TRANSITION);
        }
        if (context.work() != Work.MANUAL_COMPLETE) {
            return new Denied(Reason.GRADING_INCOMPLETE);
        }
        if (!(context.evidence() instanceof ResultEvidence result)
                || result.resultId() == null || result.predecessorResultId() != null || result.correctionId() != null) {
            return new Denied(Reason.INVALID_EVIDENCE);
        }
        if (!state.submission().equals(result.submission())) {
            return new Denied(Reason.WRONG_SUBMISSION);
        }
        return advance(state, Phase.GRADED, result.resultId(), null, Change.FIRST_RESULT_FINALIZED);
    }

    private static Decision acceptCorrection(State state, Context context) {
        if (state.phase() != Phase.GRADED) {
            return new Denied(Reason.INVALID_TRANSITION);
        }
        if (context.work() != Work.MANUAL_COMPLETE) {
            return new Denied(Reason.GRADING_INCOMPLETE);
        }
        if (!(context.evidence() instanceof CorrectionEvidence correction)
                || correction.correctionId() == null || correction.baseResultId() == null) {
            return new Denied(Reason.INVALID_EVIDENCE);
        }
        if (!state.submission().equals(correction.submission())) {
            return new Denied(Reason.WRONG_SUBMISSION);
        }
        if (!state.currentResultId().equals(correction.baseResultId())) {
            return new Denied(Reason.STALE_RESULT);
        }
        return advance(state, Phase.CORRECTION_PENDING, state.currentResultId(), correction.correctionId(),
                Change.CORRECTION_PENDING);
    }

    private static Decision applyCorrection(State state, Context context) {
        if (state.phase() != Phase.CORRECTION_PENDING) {
            return new Denied(Reason.INVALID_TRANSITION);
        }
        if (context.work() != Work.MANUAL_COMPLETE) {
            return new Denied(Reason.GRADING_INCOMPLETE);
        }
        if (!(context.evidence() instanceof ResultEvidence result) || result.resultId() == null
                || result.predecessorResultId() == null || result.correctionId() == null
                || result.resultId().equals(result.predecessorResultId())) {
            return new Denied(Reason.INVALID_EVIDENCE);
        }
        if (!state.submission().equals(result.submission())) {
            return new Denied(Reason.WRONG_SUBMISSION);
        }
        if (!state.currentResultId().equals(result.predecessorResultId())) {
            return new Denied(Reason.STALE_RESULT);
        }
        if (!state.pendingCorrectionId().equals(result.correctionId())) {
            return new Denied(Reason.WRONG_CORRECTION);
        }
        return advance(state, Phase.GRADED, result.resultId(), null, Change.RESULT_SUPERSEDED);
    }

    private static Allowed advance(State state, Phase phase, UUID resultId, UUID correctionId, Change change) {
        return new Allowed(new State(VERSION, state.submission(), phase, resultId, correctionId), change);
    }

    /** Exact internal vocabulary. Unknown versions and names never select a default transition. */
    public static <E extends Enum<E>> E parseValue(int version, Class<E> type, String value) {
        require(version == VERSION, LifecycleException.Reason.UNSUPPORTED_VERSION);
        require(type != null && value != null, LifecycleException.Reason.INVALID_INPUT);
        require(type == Phase.class || type == Event.class || type == Work.class, LifecycleException.Reason.INVALID_INPUT);
        for (E candidate : type.getEnumConstants()) {
            if (candidate.name().equals(value)) {
                return candidate;
            }
        }
        throw new LifecycleException(LifecycleException.Reason.UNKNOWN_VALUE);
    }
}
