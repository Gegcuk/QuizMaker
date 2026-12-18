package uk.gegc.quizmaker.features.attempt.api;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import uk.gegc.quizmaker.features.attempt.application.AttemptDeliveryService;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubmissionService;
import uk.gegc.quizmaker.features.attempt.application.ParticipantAttemptViewService;
import uk.gegc.quizmaker.features.attempt.application.ResponseAcceptanceService;
import uk.gegc.quizmaker.features.result.infra.scheduling.PublicPracticeResultSchedulingConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class ResponseAcceptanceActivationTest {
    private static final String FLOW = "quizmaker.attempts.practice-flow-enabled=true";
    private static final List<String> PRACTICE_FLAGS = List.of("flat-delivery", "participant-view", "response-acceptance",
            "response-batch", "practice-feedback", "submission").stream()
            .map(adapter -> "quizmaker.attempts." + adapter + "-enabled").toList();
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

    private WebApplicationContextRunner practiceFlow() {
        return runner.withUserConfiguration(PublicPracticeResultSchedulingConfig.class,
                        AttemptFormController.class, ParticipantAttemptViewController.class, AttemptSubmissionController.class)
                .withBean(AttemptDeliveryService.class, () -> mock(AttemptDeliveryService.class))
                .withBean(ParticipantAttemptViewService.class, () -> mock(ParticipantAttemptViewService.class))
                .withBean(AttemptSubmissionService.class, () -> mock(AttemptSubmissionService.class))
                .withPropertyValues(FLOW, "quizmaker.attempts.practice-start-enabled=true");
    }

    static Stream<Arguments> incompletePracticeFlags() {
        return PRACTICE_FLAGS.stream().flatMap(flag -> Stream.of(null, "false", "1", "on", "yes")
                .map(value -> Arguments.of(flag, value)));
    }

    @ParameterizedTest @MethodSource("incompletePracticeFlags")
    void publicPracticeCannotStartWithAMissingControllerFlag(String flag, String invalid) {
        var configuration = practiceFlow().withPropertyValues(PRACTICE_FLAGS.stream()
                .filter(other -> !other.equals(flag)).map(other -> other + "=true").toArray(String[]::new));
        if (invalid != null) configuration = configuration.withPropertyValues(flag + "=" + invalid);
        configuration.run(context -> assertThat(context).hasFailed().getFailure()
                .hasRootCauseMessage("Public practice requires " + flag));
    }

    @Test void springTrueValuesEnableStartAndAllRequiredControllers() {
        practiceFlow().withPropertyValues(PRACTICE_FLAGS.stream().map(flag -> flag + "=TrUe").toArray(String[]::new))
                .run(context -> assertThat(context).hasSingleBean(PublicPracticeStartController.class)
                        .hasSingleBean(AttemptFormController.class).hasSingleBean(ParticipantAttemptViewController.class)
                        .hasSingleBean(ResponseAcceptanceController.class).hasSingleBean(ResponseBatchController.class)
                        .hasSingleBean(PracticeHintController.class).hasSingleBean(AttemptSubmissionController.class));
    }
}
