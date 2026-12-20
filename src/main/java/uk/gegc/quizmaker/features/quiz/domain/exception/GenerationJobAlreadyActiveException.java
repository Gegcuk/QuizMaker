package uk.gegc.quizmaker.features.quiz.domain.exception;

public class GenerationJobAlreadyActiveException extends RuntimeException {
    public GenerationJobAlreadyActiveException() {
        super("A quiz-generation job is already active. Wait for it to finish before starting another job.");
    }
}
