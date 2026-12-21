package uk.gegc.quizmaker.features.attempt.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class FormalExamStartActivationTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withBean(AttemptStartService.class, () -> mock(AttemptStartService.class))
            .withUserConfiguration(FormalExamStartController.class);

    @Test void routeRequiresExplicitActivation() {
        runner.run(context -> assertThat(context).doesNotHaveBean(FormalExamStartController.class));
        runner.withPropertyValues("quizmaker.attempts.formal-exam-flow-enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(FormalExamStartController.class));
        runner.withPropertyValues("quizmaker.attempts.formal-exam-flow-enabled=true")
                .run(context -> assertThat(context).hasSingleBean(FormalExamStartController.class));
    }
}
