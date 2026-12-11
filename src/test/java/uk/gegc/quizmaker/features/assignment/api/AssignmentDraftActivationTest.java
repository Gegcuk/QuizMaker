package uk.gegc.quizmaker.features.assignment.api;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import uk.gegc.quizmaker.features.assignment.application.AssignmentPublicationService;
import uk.gegc.quizmaker.features.assignment.application.AssignmentStopService;
import uk.gegc.quizmaker.shared.api.docs.ApiDocumentationService;
import uk.gegc.quizmaker.shared.config.OpenApiGroupConfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AssignmentDraftActivationTest {
    @Test
    void controllerAndDiscoveryRequireTheSameExplicitOptIn() {
        var context = new ApplicationContextRunner()
                .withUserConfiguration(AssignmentDraftController.class, AssignmentPublishController.class,
                        OpenApiGroupConfig.class, ApiDocumentationService.class)
                .withBean(AssignmentPublicationService.class, () -> mock(AssignmentPublicationService.class));
        context.run(app -> assertAvailability(app, false, false));
        for (var value : new String[]{"false", "on", "true"}) {
            context.withPropertyValues(AssignmentDraftController.ENABLED_PROPERTY + "=" + value)
                    .run(app -> assertAvailability(app, value.equals("true"), false));
            context.withPropertyValues(AssignmentPublishController.ENABLED_PROPERTY + "=" + value)
                    .run(app -> assertAvailability(app, false, false));
            context.withPropertyValues(AssignmentDraftController.ENABLED_PROPERTY + "=true",
                            AssignmentPublishController.ENABLED_PROPERTY + "=" + value)
                    .run(app -> assertAvailability(app, true, value.equals("true")));
        }
    }

    @Test
    void stopRoutesRequireTheirOwnOptInAndTheAssignmentsGroup() {
        var context = new ApplicationContextRunner()
                .withUserConfiguration(AssignmentStopController.class, OpenApiGroupConfig.class, ApiDocumentationService.class)
                .withBean(AssignmentStopService.class, () -> mock(AssignmentStopService.class));
        String drafts = AssignmentDraftController.ENABLED_PROPERTY + "=true";
        String stops = AssignmentStopController.ENABLED_PROPERTY + "=true";
        context.withPropertyValues(drafts).run(app -> assertThat(app).doesNotHaveBean(AssignmentStopController.class));
        context.withPropertyValues(stops).run(app -> assertThat(app).doesNotHaveBean(AssignmentStopController.class));
        context.withPropertyValues(drafts, stops).run(app -> {
            assertThat(app).hasSingleBean(AssignmentStopController.class);
            assertThat(app).hasBean("assignmentsGroup");
        });
    }

    private void assertAvailability(org.springframework.context.ApplicationContext app, boolean drafts, boolean publication) {
        assertThat(app.containsBean("assignmentDraftController")).isEqualTo(drafts);
        assertThat(app.containsBean("assignmentPublishController")).isEqualTo(publication);
        assertThat(app.containsBean("assignmentsGroup")).isEqualTo(drafts);
        var summary = app.getBean(ApiDocumentationService.class);
        var groups = summary.listGroups().stream().filter(group -> group.group().equals("assignments")).toList();
        if (drafts) {
            assertThat(groups).singleElement().satisfies(group -> {
                assertThat(group.description().contains("publish")).isEqualTo(publication);
            });
        } else {
            assertThat(groups).isEmpty();
        }
    }
}
