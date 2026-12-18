package uk.gegc.quizmaker.features.quiz.domain.model.revision;

/** Bounded diagnostics for author-supplied scenario input. */
public final class ScenarioAuthoringException extends RuntimeException {
    public enum Reason { INVALID_GRAPH, INVALID_SOURCE, UNSUPPORTED_QUESTION, INVALID_PREVIEW_STEP }

    private final Reason reason;
    private final String path;

    public ScenarioAuthoringException(Reason reason, String path) {
        super(reason.name(), null, false, true);
        this.reason = reason;
        this.path = path;
    }

    public Reason reason() { return reason; }

    public String path() { return path; }
}
