package uk.gegc.quizmaker.features.quiz.application.generation;

import uk.gegc.quizmaker.features.quiz.domain.model.GenerationOperationType;

import java.util.UUID;

public interface QuizGenerationStartAllowance {
    /** Rejects a known exhausted allowance, unavailable admission store, or active job before source preparation. */
    void checkAvailable(UUID userId, GenerationOperationType operation);

    /** Debits a fresh start in the transaction that accepts the job. */
    void debit(UUID userId, GenerationOperationType operation);

    void recordReplay(GenerationOperationType operation);
}
