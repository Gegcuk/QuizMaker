package uk.gegc.quizmaker.features.quiz.application;

import java.util.UUID;

public interface ScenarioAuthorInspection {
    /** Current quiz author and source authority in the inspection transaction. */
    boolean allows(UUID actor, UUID quiz, UUID revision);
}
