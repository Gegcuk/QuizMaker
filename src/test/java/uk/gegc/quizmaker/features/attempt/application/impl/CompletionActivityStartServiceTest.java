package uk.gegc.quizmaker.features.attempt.application.impl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class CompletionActivityStartServiceTest {
    @ParameterizedTest
    @ValueSource(strings = {"completion-activity-start-enabled", "ungraded-participant-enabled",
            "participant-view-enabled", "response-acceptance-enabled", "submission-enabled"})
    void numericTruthDoesNotEnableAnyRequiredOperation(String flag) {
        var environment = openEnvironment();
        environment.setProperty("quizmaker.attempts." + flag, "1");
        assertThat(CompletionActivityStartServiceImpl.participantFlowEnabled(environment)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "yes", "on", "", " true "})
    void onlyTheControllerValueEnablesParticipantView(String value) {
        var environment = openEnvironment();
        environment.setProperty("quizmaker.attempts.participant-view-enabled", value);
        assertThat(CompletionActivityStartServiceImpl.participantFlowEnabled(environment)).isFalse();
    }

    @Test
    void actualTrueValuesOpenTheFlowAndMissingSettingsKeepItClosed() {
        assertThat(CompletionActivityStartServiceImpl.participantFlowEnabled(openEnvironment())).isTrue();
        assertThat(CompletionActivityStartServiceImpl.participantFlowEnabled(new MockEnvironment())).isFalse();
    }

    private static MockEnvironment openEnvironment() {
        return new MockEnvironment()
                .withProperty("quizmaker.attempts.completion-activity-start-enabled", "true")
                .withProperty("quizmaker.attempts.ungraded-participant-enabled", "true")
                .withProperty("quizmaker.attempts.participant-view-enabled", "TRUE")
                .withProperty("quizmaker.attempts.response-acceptance-enabled", "true")
                .withProperty("quizmaker.attempts.submission-enabled", "true");
    }
}
