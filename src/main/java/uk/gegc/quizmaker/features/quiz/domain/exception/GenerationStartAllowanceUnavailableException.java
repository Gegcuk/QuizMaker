package uk.gegc.quizmaker.features.quiz.domain.exception;

public class GenerationStartAllowanceUnavailableException extends RuntimeException {
    public GenerationStartAllowanceUnavailableException() {
        super("The quiz-generation start allowance is temporarily unavailable. Retry with the same Idempotency-Key.");
    }
}
