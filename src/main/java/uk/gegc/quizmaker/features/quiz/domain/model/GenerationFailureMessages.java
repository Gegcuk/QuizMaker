package uk.gegc.quizmaker.features.quiz.domain.model;

import java.util.Set;

/** Only server-authored messages may cross the job, billing and public status boundaries. */
public final class GenerationFailureMessages {
    public static final String UNEXPECTED = "Generation failed. Please try again later.";
    public static final String NO_OUTPUT = "Generation failed. No usable questions were generated. Check the source and settings.";
    public static final String EMPTY_SELECTION = "Generation failed. No content matched your selection. Check the selected chapters or chunks.";
    public static final String COVERAGE = "Generation failed: Generated question coverage did not exceed the required threshold";
    public static final String COVERAGE_STORAGE = "Generation failed: Coverage persistence unavailable";
    public static final String DEADLINE = "Generation failed. The time limit was reached before enough questions were ready.";
    public static final String INVALID_SOURCE = "Generation failed: Invalid or ambiguous source chunk index";
    public static final String FINALIZATION = "Generation could not be finalized. No quiz was created; any reserved balance will be released automatically.";

    private static final Set<String> KNOWN = Set.of(
            UNEXPECTED, NO_OUTPUT, EMPTY_SELECTION, COVERAGE, COVERAGE_STORAGE, DEADLINE, INVALID_SOURCE, FINALIZATION,
            "AI service unavailable", "AI service temporarily unavailable",
            "Generated question coverage did not exceed the required threshold",
            "Cancelled by user", "Force cancelled by user",
            "Job timed out before processing could start",
            "Job timed out before processing could start (auto-cancelled to allow new job)",
            "Unsupported generation work schema", "Generation deadline exceeded before recovery",
            "Generation recovery attempts exhausted", "Generation reservation expired before recovery",
            "Generation source changed or is unavailable", "Generation execution failed");

    private GenerationFailureMessages() { }

    /** Historical rows may contain exception text. Never pass through arbitrary prefixes or suffixes. */
    public static String safe(String message) {
        if (message == null || KNOWN.contains(message)) return message;
        return UNEXPECTED;
    }
}
