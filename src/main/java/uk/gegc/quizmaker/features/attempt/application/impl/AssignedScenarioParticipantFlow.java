package uk.gegc.quizmaker.features.attempt.application.impl;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class AssignedScenarioParticipantFlow {
    private final boolean enabled;

    public AssignedScenarioParticipantFlow(Environment environment) {
        // Match the participant controllers' ConditionalOnProperty checks at startup.
        enabled = List.of("quizmaker.attempts.branch-participant-enabled",
                        "quizmaker.attempts.participant-view-enabled",
                        "quizmaker.attempts.response-acceptance-enabled",
                        "quizmaker.attempts.submission-enabled")
                .stream().allMatch(property -> "true".equalsIgnoreCase(environment.getProperty(property)));
    }

    public boolean enabled() {
        return enabled;
    }
}
