package uk.gegc.quizmaker.features.attempt.application.impl;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import uk.gegc.quizmaker.features.attempt.api.NavigationController;
import uk.gegc.quizmaker.features.attempt.api.ParticipantAttemptViewController;
import uk.gegc.quizmaker.features.attempt.api.SectionProgressController;
import uk.gegc.quizmaker.features.attempt.application.NavigationService;
import uk.gegc.quizmaker.features.attempt.application.ParticipantAttemptViewService;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.application.StructuredFormMaterializer;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.StructuredFormRepository;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentReader;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService.Access;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class SectionedAttemptStartActivationTest {
    private static final String ATTEMPTS = "quizmaker.attempts.";
    private static final String LAUNCH = ATTEMPTS + "sectioned-start.";
    private final UUID quiz = UUID.randomUUID();
    private final UUID flat = UUID.randomUUID();
    private final Access access = new Access(quiz, UUID.randomUUID(), true, false, flat, 1);
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(SectionedAttemptStart.class, SectionProgressController.class,
                    NavigationController.class, ParticipantAttemptViewController.class)
            .withBean(SectionExecutionPolicyRepository.class, () -> mock(SectionExecutionPolicyRepository.class))
            .withBean(StructuredFormMaterializer.class, () -> mock(StructuredFormMaterializer.class))
            .withBean(StructuredFormRepository.class, () -> mock(StructuredFormRepository.class))
            .withBean(QuizCaseContentReader.class, () -> mock(QuizCaseContentReader.class))
            .withBean(SectionProgressService.class, () -> mock(SectionProgressService.class))
            .withBean(NavigationService.class, () -> mock(NavigationService.class))
            .withBean(ParticipantAttemptViewService.class, () -> mock(ParticipantAttemptViewService.class))
            .withPropertyValues(ATTEMPTS + "response-acceptance-enabled=true", ATTEMPTS + "submission-enabled=true",
                    ATTEMPTS + "practice-flow-enabled=true", "quizmaker.attempt-expiry.enabled=true")
            .withPropertyValues(LAUNCH + "enabled=true", LAUNCH + "quiz-id=" + quiz, LAUNCH + "flat-revision-id=" + flat,
                    LAUNCH + "publication-version=1", LAUNCH + "structured-revision-id=" + UUID.randomUUID(),
                    LAUNCH + "section-policy-id=" + UUID.randomUUID());

    @ParameterizedTest
    @CsvSource({
            "true, true, true, true, true, true",
            "TRUE, True, tRuE, true, true, true",
            "false, true, true, false, true, true",
            "1, true, true, false, true, true",
            "true, 1, true, true, false, true",
            "true, on, true, true, false, true",
            "true, true, yes, true, true, false",
            "true, , true, true, false, true"
    })
    void freshStartRequiresEveryParticipantController(String sections, String navigation, String view,
            boolean hasProgress, boolean hasNavigation, boolean hasView) {
        var configured = runner.withPropertyValues(ATTEMPTS + "section-commands-enabled=" + sections,
                ATTEMPTS + "participant-view-enabled=" + view);
        if (navigation != null) {
            configured = configured.withPropertyValues(ATTEMPTS + "navigation-commands-enabled=" + navigation);
        }
        configured.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBeansOfType(SectionProgressController.class).size()).isEqualTo(hasProgress ? 1 : 0);
            assertThat(context.getBeansOfType(NavigationController.class).size()).isEqualTo(hasNavigation ? 1 : 0);
            assertThat(context.getBeansOfType(ParticipantAttemptViewController.class).size()).isEqualTo(hasView ? 1 : 0);
            var start = context.getBean(SectionedAttemptStart.class);
            if (hasProgress && hasNavigation && hasView) {
                assertThatCode(() -> start.requireFreshPublication(access, 1)).doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> start.requireFreshPublication(access, 1))
                        .isInstanceOfSatisfying(AttemptStartException.class,
                                failure -> assertThat(failure.reason()).isEqualTo(AttemptStartException.Reason.STARTS_PAUSED));
            }
        });
    }
    @ParameterizedTest
    @ValueSource(strings = {"quizmaker.attempt-expiry.enabled", "quizmaker.attempts.practice-flow-enabled",
            "quizmaker.attempts.submission-enabled", "quizmaker.attempts.response-acceptance-enabled"})
    void freshStartRequiresAnswerCompletionAndBothWorkers(String setting) {
        runner.withPropertyValues(ATTEMPTS + "section-commands-enabled=true", ATTEMPTS + "navigation-commands-enabled=true",
                ATTEMPTS + "participant-view-enabled=true", setting + "=false").run(context -> {
            assertThat(context).hasNotFailed();
            assertThatThrownBy(() -> context.getBean(SectionedAttemptStart.class).requireFreshPublication(access, 1))
                    .isInstanceOfSatisfying(AttemptStartException.class,
                            failure -> assertThat(failure.reason()).isEqualTo(AttemptStartException.Reason.STARTS_PAUSED));
        });
    }
}
