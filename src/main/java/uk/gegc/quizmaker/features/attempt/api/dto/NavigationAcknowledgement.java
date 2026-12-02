package uk.gegc.quizmaker.features.attempt.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.*;
import uk.gegc.quizmaker.features.attempt.application.NavigationService;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "NavigateAttemptAcknowledgement", description = "Original committed metadata on identical replay, including after later navigation/completion. Contains no question or answer content. A permitted view of a closed section omits navigation and returns only VIEW_ATTEMPT.")
public record NavigationAcknowledgement(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID attemptId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID formItemId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") long stateVersion,
        NavigationPosition navigation,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Command families supported at the original navigation boundary. Each target and current access are revalidated; this is not an answer/edit grant.") List<Action> allowedActions,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean replayed) {
    public enum Action { VIEW_ATTEMPT, NAVIGATE_TO_ITEM }
    public NavigationAcknowledgement { allowedActions = List.copyOf(allowedActions); }
    public static NavigationAcknowledgement from(NavigationService.Result result) {
        var actions = result.sectioned() && result.cursor() == null
                ? List.of(Action.VIEW_ATTEMPT) : List.of(Action.VIEW_ATTEMPT, Action.NAVIGATE_TO_ITEM);
        return new NavigationAcknowledgement(result.attemptId(), result.formItemId(), result.stateVersion(), NavigationPosition.from(result.cursor()),
                actions, result.replayed());
    }
}
