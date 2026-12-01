package uk.gegc.quizmaker.features.attempt.application;

import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.GlobalPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.SectionOverride;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.CompletionMode;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.require;

/** Internal, author-scoped publication against an existing immutable quiz revision. */
public interface SectionExecutionPolicyService {
    SectionExecutionPolicy preview(UUID quizId, UUID revisionId, Settings settings);

    Publication publish(Command command);

    /** Retrieve the exact evidence identified by a captured policy ID; there is no implicit current head. */
    Publication read(UUID quizId, UUID revisionId, UUID policyId);

    /** The global base is a server-resolved policy for this exact revision. */
    record Settings(int version, GlobalPolicy global, CompletionMode completionMode, List<SectionOverride> overrides) {
        public Settings {
            require(global != null && global.base() != null && global.timeoutScope() != null && completionMode != null
                    && overrides != null && overrides.stream().allMatch(Objects::nonNull), INVALID_INPUT);
            overrides = List.copyOf(overrides);
        }
    }

    record Command(UUID quizId, UUID revisionId, UUID commandId, Settings settings) {
        public Command {
            require(quizId != null && revisionId != null && commandId != null && settings != null, INVALID_INPUT);
        }
    }

    record Publication(UUID id, Instant publishedAt, SectionExecutionPolicy policy, boolean replayed) {}
}
