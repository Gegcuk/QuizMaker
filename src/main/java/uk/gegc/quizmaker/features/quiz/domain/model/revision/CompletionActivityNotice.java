package uk.gegc.quizmaker.features.quiz.domain.model.revision;

/** The exact notice text is versioned alongside the immutable activity settings. */
public final class CompletionActivityNotice {
    public static final int VERSION = 1;

    public enum Audience { PERSONAL, ASSIGNED }

    private CompletionActivityNotice() { }

    public static boolean supports(int version) { return version == 1; }

    public static String text(int version, Audience audience) {
        if (!supports(version)) throw new PublicationException(PublicationException.Reason.UNSUPPORTED_VERSION);
        return switch (audience) {
            case PERSONAL -> "Your answers are checked and discarded. Your participation and completion are recorded. "
                    + "This activity has no score or grade.";
            case ASSIGNED -> "Your answers are checked and discarded. Your participation and completion are recorded. "
                    + "This activity has no score or grade. An authorized teacher can see your name, status, "
                    + "completion time and how many questions you answered out of the total. "
                    + "Teachers cannot see your individual answers or question-by-question progress.";
        };
    }
}
