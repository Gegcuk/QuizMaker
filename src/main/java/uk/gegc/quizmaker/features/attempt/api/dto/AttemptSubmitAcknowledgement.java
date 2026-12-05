package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.AttemptSubmissionService;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;

@Schema(name = "AttemptSubmitAcknowledgement", description = "Confirmation of the saved terminal submission. Grading and result release have separate contracts.")
public record AttemptSubmitAcknowledgement(UUID attemptId, UUID submissionId, long stateVersion, boolean replayed,
        @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, allowableValues = {"SUBMITTED"},
                description = "Execution state at the original submission version.")
        AttemptLifecycle.Execution execution,
        @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, allowableValues = {"COMPLETE"},
                description = "The answer collection is closed. Unanswered items may remain if policy permitted submission.")
        AttemptLifecycle.AnswerCollection answerCollection,
        @ArraySchema(minItems = 1, maxItems = 1, schema = @Schema(allowableValues = {"VIEW_ATTEMPT"}),
                arraySchema = @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED,
                        description = "Advisory actions for the saved state. Reading the attempt still requires current ATTEMPT_READ and resource access."))
        List<AttemptCommands.Type> allowedActions) {

    public static AttemptSubmitAcknowledgement from(AttemptSubmissionService.Result value) {
        // A successful submit receipt identifies the original voluntary terminal transition.
        return new AttemptSubmitAcknowledgement(value.attemptId(), value.submissionId(), value.stateVersion(), value.replayed(),
                AttemptLifecycle.Execution.SUBMITTED, AttemptLifecycle.AnswerCollection.COMPLETE,
                List.of(AttemptCommands.Type.VIEW_ATTEMPT));
    }
}
