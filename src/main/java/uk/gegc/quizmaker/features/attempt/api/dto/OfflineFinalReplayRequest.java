package uk.gegc.quizmaker.features.attempt.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;

@Schema(name = "OfflineFinalReplayRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record OfflineFinalReplayRequest(@NotNull @Min(1) @Max(1) Integer version,
        @NotEmpty @Size(max = 500) List<@NotNull @Valid Command> commands) {

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "type")
    @JsonSubTypes({@JsonSubTypes.Type(value = Answer.class, name = "SUBMIT_ANSWER"),
            @JsonSubTypes.Type(value = Submit.class, name = "SUBMIT_ATTEMPT")})
    @Schema(name = "OfflineFinalCommand", oneOf = {Answer.class, Submit.class}, discriminatorProperty = "type",
            discriminatorMapping = {@DiscriminatorMapping(value = "SUBMIT_ANSWER", schema = Answer.class),
                    @DiscriminatorMapping(value = "SUBMIT_ATTEMPT", schema = Submit.class)})
    public sealed interface Command permits Answer, Submit { }

    @Schema(name = "OfflineAcceptResponse", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Answer(@NotNull @Min(1) @Max(1) Integer version, @NotNull @Positive @Max(Long.MAX_VALUE - 1) Long sequence,
            @NotNull UUID commandId, @NotNull @Min(0) Long expectedStateVersion, @NotNull UUID formItemId,
            @NotNull @Valid @Schema(oneOf = {AcceptResponseRequest.Single.class, AcceptResponseRequest.Multiple.class,
                    AcceptResponseRequest.Truth.class, AcceptResponseRequest.Ordering.class, AcceptResponseRequest.Gaps.class,
                    AcceptResponseRequest.Open.class, AcceptResponseRequest.Matching.class, AcceptResponseRequest.Compliance.class})
            AcceptResponseRequest.Response response) implements Command {
        @JsonProperty("type") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "SUBMIT_ANSWER")
        public String type() { return "SUBMIT_ANSWER"; }

        @Override public String toString() { return "OfflineAcceptResponse[redacted]"; }
    }

    @Schema(name = "OfflineSubmitAttempt", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Submit(@NotNull @Min(1) @Max(1) Integer version, @NotNull @Positive @Max(Long.MAX_VALUE - 1) Long sequence,
            @NotNull UUID commandId, @NotNull @Min(0) Long expectedStateVersion, @NotNull Boolean completionConfirmed) implements Command {
        @JsonProperty("type") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "SUBMIT_ATTEMPT")
        public String type() { return "SUBMIT_ATTEMPT"; }

        @Override public String toString() { return "OfflineSubmitAttempt[redacted]"; }
    }

    @Override public String toString() { return "OfflineFinalReplayRequest[redacted]"; }
}
