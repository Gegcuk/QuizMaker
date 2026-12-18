package uk.gegc.quizmaker.features.attempt.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ResponseAcceptanceActivationTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
            .withBean(ResponseAcceptanceService.class, () -> mock(ResponseAcceptanceService.class))
            .withBean(uk.gegc.quizmaker.features.attempt.application.AttemptStartService.class,
                    () -> mock(uk.gegc.quizmaker.features.attempt.application.AttemptStartService.class))
            .withBean(uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService.class,
                    () -> mock(uk.gegc.quizmaker.features.attempt.application.ResponseBatchAcceptanceService.class))
            .withBean(com.fasterxml.jackson.databind.ObjectMapper.class, com.fasterxml.jackson.databind.ObjectMapper::new)
            .withBean(uk.gegc.quizmaker.features.attempt.application.PracticeHintService.class,
                    () -> mock(uk.gegc.quizmaker.features.attempt.application.PracticeHintService.class))
            .withUserConfiguration(PracticeHintController.class, ResponseAcceptanceJsonConfig.class, ResponseAcceptanceController.class,
                    ResponseBatchController.class, ResponseBatchJsonConfig.class, PublicPracticeStartController.class);

    @Test void absentOrFalseGateDoesNotRegisterTheEndpoint() {
        runner.run(context -> assertThat(context).doesNotHaveBean(ResponseAcceptanceController.class));
        runner.run(context -> assertThat(context).doesNotHaveBean(ResponseBatchController.class).doesNotHaveBean(ResponseBatchJsonConfig.class));
        runner.withPropertyValues("quizmaker.attempts.response-acceptance-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ResponseAcceptanceController.class));
        runner.withPropertyValues("quizmaker.attempts.response-batch-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(ResponseBatchController.class).doesNotHaveBean(ResponseBatchJsonConfig.class));
    }
    @Test void explicitTestActivationRegistersTheEndpoint() {
        runner.withPropertyValues("quizmaker.attempts.response-acceptance-enabled=true")
                .run(context -> assertThat(context).hasSingleBean(ResponseAcceptanceController.class));
    }
    @Test void hintsRequireExplicitActivationAndDoNotEnableOtherOperations() {
        runner.withPropertyValues("quizmaker.attempts.response-acceptance-enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(PracticeHintController.class));
        runner.withPropertyValues("quizmaker.attempts.practice-feedback-enabled=true")
                .run(context -> assertThat(context).hasSingleBean(PracticeHintController.class)
                        .hasSingleBean(ResponseAcceptanceJsonConfig.class).doesNotHaveBean(ResponseAcceptanceController.class));
    }

    @Test void batchRequiresItsOwnExplicitGate() {
        runner.withPropertyValues("quizmaker.attempts.response-acceptance-enabled=true").run(context ->
                assertThat(context).hasSingleBean(ResponseAcceptanceController.class).doesNotHaveBean(ResponseBatchController.class));
        runner.withPropertyValues("quizmaker.attempts.response-batch-enabled=true").run(context ->
                assertThat(context).hasSingleBean(ResponseBatchController.class).hasSingleBean(ResponseBatchJsonConfig.class)
                        .doesNotHaveBean(ResponseAcceptanceController.class));
    }

    @Test void publicPracticeRouteIsAbsentByDefaultAndStaysRegisteredWhenOnlyStartsArePaused() {
        runner.run(context -> assertThat(context).doesNotHaveBean(PublicPracticeStartController.class));
        runner.withPropertyValues("quizmaker.attempts.practice-start-enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(PublicPracticeStartController.class));
        runner.withPropertyValues("quizmaker.attempts.practice-flow-enabled=true", "quizmaker.attempts.practice-start-enabled=false")
                .run(context -> assertThat(context).hasSingleBean(PublicPracticeStartController.class));
    }
}
