package uk.gegc.quizmaker;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.context.NestedTestConfiguration;
import uk.gegc.quizmaker.features.article.domain.repository.ArticleRepositoryTest;
import uk.gegc.quizmaker.features.billing.integration.BillingIntegrationTest;
import uk.gegc.quizmaker.features.quiz.api.QuizExportControllerIntegrationTest;
import uk.gegc.quizmaker.features.quiz.application.QuizSingleChunkGenerationIntegrationTest;
import uk.gegc.quizmaker.features.quizgroup.QuizGroupIntegrationTest;
import uk.gegc.quizmaker.features.repetition.api.RepetitionControllerQueryIntegrationTest;
import uk.gegc.quizmaker.features.result.domain.repository.QuizAnalyticsSnapshotRepositoryTest;
import uk.gegc.quizmaker.shared.testing.SharedRollbackContext;

import static org.springframework.test.context.NestedTestConfiguration.EnclosingConfiguration.OVERRIDE;

/** Full application tests with the same test profile, mock configuration and rollback boundary. */
@ExtendWith(SharedRollbackContext.class)
class TransactionalFeaturesIntegrationTest extends BaseIntegrationTest {
    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Articles extends ArticleRepositoryTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Billing extends BillingIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class QuizAnalytics extends QuizAnalyticsSnapshotRepositoryTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class QuizExport extends QuizExportControllerIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class QuizGroups extends QuizGroupIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class QuizGeneration extends QuizSingleChunkGenerationIntegrationTest {}

    @Nested
    @NestedTestConfiguration(OVERRIDE)
    class Repetition extends RepetitionControllerQueryIntegrationTest {}
}
