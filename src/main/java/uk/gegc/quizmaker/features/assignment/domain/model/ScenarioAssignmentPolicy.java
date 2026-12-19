package uk.gegc.quizmaker.features.assignment.domain.model;

import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContractException.Reason.INVALID_SNAPSHOT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContractException.require;

public record ScenarioAssignmentPolicy(Long attemptLimit, boolean requireAllAnswers) {
    public static final PresetReference REFERENCE = new PresetReference("ASSIGNED_SCENARIO", 1);

    public ScenarioAssignmentPolicy {
        require(attemptLimit == null || attemptLimit > 0, INVALID_SNAPSHOT);
    }
}
