package uk.gegc.quizmaker.features.attempt.application.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class AssignedScenarioParticipantFlowTest {
    @ParameterizedTest
    @ValueSource(strings = {"branch-participant-enabled", "participant-view-enabled",
            "response-acceptance-enabled", "submission-enabled"})
    void requiresEachParticipantOperationAtStartup(String disabled) {
        var environment = activeEnvironment();
        environment.setProperty("quizmaker.attempts." + disabled, "false");
        assertThat(new AssignedScenarioParticipantFlow(environment).enabled()).isFalse();
    }

    @Test
    void startsWhenAllParticipantOperationsAreEnabled() {
        assertThat(new AssignedScenarioParticipantFlow(new MockEnvironment()).enabled()).isFalse();
        assertThat(new AssignedScenarioParticipantFlow(activeEnvironment()).enabled()).isTrue();
    }

    private static MockEnvironment activeEnvironment() {
        return new MockEnvironment().withProperty("quizmaker.attempts.branch-participant-enabled", "true")
                .withProperty("quizmaker.attempts.participant-view-enabled", "true")
                .withProperty("quizmaker.attempts.response-acceptance-enabled", "true")
                .withProperty("quizmaker.attempts.submission-enabled", "true");
    }
}
