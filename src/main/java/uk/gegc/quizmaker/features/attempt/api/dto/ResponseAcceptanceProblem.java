package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseInput;

import java.net.URI;
import java.time.Instant;
import java.util.UUID;

/** Named schema for the ProblemDetail emitted for semantic response validation. */
@Schema(name = "ResponseAcceptanceProblem")
public record ResponseAcceptanceProblem(
        URI type, String title, int status, String detail,
        @Schema(type = "string", format = "uri-reference") URI instance,
        @Schema(allowableValues = {"RESPONSE_INVALID_INPUT", "RESPONSE_UNSUPPORTED"}) String code,
        Instant timestamp,
        @Schema(description = "Present only when validation rejected the field of a confirmed, answerable form item.")
        InvalidField invalidField) {

    @Schema(name = "InvalidParticipantResponseField")
    public record InvalidField(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID formItemId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "The same stable control code returned as accessibility.responseField in the permitted form item.")
            ResponseInput.Field field) {
        @Override public String toString() { return "InvalidParticipantResponseField[field=" + field + "]"; }
    }
}
