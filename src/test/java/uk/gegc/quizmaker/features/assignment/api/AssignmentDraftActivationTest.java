package uk.gegc.quizmaker.features.assignment.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import uk.gegc.quizmaker.features.assignment.application.AssignmentPublicationService;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AssignmentDraftActivationTest {
    @Test
    void controllerAndDiscoveryRequireTheSameExplicitOptIn() {
        var context = new ApplicationContextRunner()
                .withUserConfiguration(AssignmentDraftController.class, OpenApiGroupConfig.class, ApiDocumentationService.class)
                .withBean(AssignmentPublicationService.class, () -> mock(AssignmentPublicationService.class));
        context.run(app -> assertAvailability(app, false));
        for (var value : new String[]{"false", "on", "true"}) {
            context.withPropertyValues(AssignmentDraftController.ENABLED_PROPERTY + "=" + value)
                    .run(app -> assertAvailability(app, value.equals("true")));
        }
    }

    private void assertAvailability(org.springframework.context.ApplicationContext app, boolean enabled) {
        assertThat(app.containsBean("assignmentDraftController")).isEqualTo(enabled);
        assertThat(app.containsBean("assignmentsGroup")).isEqualTo(enabled);
        var summary = app.getBean(ApiDocumentationService.class);
        assertThat(summary.listGroups().stream().anyMatch(group -> group.group().equals("assignments"))).isEqualTo(enabled);
    }
}
