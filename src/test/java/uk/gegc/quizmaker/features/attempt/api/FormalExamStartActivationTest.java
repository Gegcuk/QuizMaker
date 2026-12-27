package uk.gegc.quizmaker.features.attempt.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.AccommodationInspectionService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class FormalExamStartActivationTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withBean(AttemptStartService.class, () -> mock(AttemptStartService.class))
            .withBean(AccommodationInspectionService.class, () -> mock(AccommodationInspectionService.class))
            .withUserConfiguration(FormalExamStartController.class, AccommodatedExamController.class, AccommodationInspectionController.class);

    @Test void accommodationsRequireExplicitOptInAndStartStillRequiresFormalFlow() {
        runner.withPropertyValues("quizmaker.attempts.formal-exam-flow-enabled=true").run(context ->
                assertThat(context).doesNotHaveBean(AccommodatedExamController.class).doesNotHaveBean(AccommodationInspectionController.class));
        var enabled = runner.withPropertyValues("quizmaker.attempts.accommodation-api-enabled=true");
        enabled.run(context -> assertThat(context).doesNotHaveBean(AccommodatedExamController.class)
                .hasSingleBean(AccommodationInspectionController.class));
        enabled.withPropertyValues("quizmaker.attempts.formal-exam-flow-enabled=true").run(context ->
                assertThat(context).hasSingleBean(AccommodatedExamController.class).hasSingleBean(FormalExamStartController.class));
    }

    @Test void routeRequiresExplicitActivation() {
        runner.run(context -> assertThat(context).doesNotHaveBean(FormalExamStartController.class));
        runner.withPropertyValues("quizmaker.attempts.formal-exam-flow-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(FormalExamStartController.class));
        runner.withPropertyValues("quizmaker.attempts.formal-exam-flow-enabled=true")
                .run(context -> assertThat(context).hasSingleBean(FormalExamStartController.class));
    }
}
