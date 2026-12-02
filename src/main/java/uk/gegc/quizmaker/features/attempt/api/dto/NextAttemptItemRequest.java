package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

@Schema(name = "NextAttemptItemRequest", description = "Advance ONE_AT_A_TIME or request first delivery in a structured form. The server selects the content under the captured rules.")
public record NextAttemptItemRequest(
        @NotNull @PositiveOrZero @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0") Long expectedStateVersion,
        @NotNull @PositiveOrZero @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0",
                description = "Saved navigation version, or zero before the first section item is ever delivered.") Long expectedNavigationVersion,
        @PositiveOrZero @Schema(minimum = "0", description = "Required for explicit first delivery in a section. Use the saved section version.") Long expectedSectionVersion) {
    @Override public String toString() { return "NextAttemptItemRequest[redacted]"; }
}
