package uk.gegc.quizmaker.controller;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.context.NestedTestConfiguration;
import uk.gegc.quizmaker.BaseIntegrationTest;
import uk.gegc.quizmaker.shared.testing.SharedRollbackContext;

import static org.springframework.test.context.NestedTestConfiguration.EnclosingConfiguration.OVERRIDE;

/** Only the outer suite closes the context. Each case still gets its own test transaction. */
@ExtendWith(SharedRollbackContext.class)
class QuizHttpIntegrationTest extends BaseIntegrationTest {
    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Attempts extends AttemptControllerIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Reviews extends AttemptReviewSimpleIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Quizzes extends QuizControllerIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Questions extends QuestionControllerIntegrationTest {}
}
