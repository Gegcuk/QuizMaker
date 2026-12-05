package uk.gegc.quizmaker.features.attempt.api.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands.Type;

@Schema(name = "OfflineDraftReplayRequest")
public record OfflineDraftReplayRequest(@NotNull @Min(1) @Max(1) Integer version,
        @NotEmpty @Size(max = 500) List<@NotNull @Valid Command> commands) {

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "type")
    @JsonSubTypes({@JsonSubTypes.Type(value = Save.class, name = "SAVE_DRAFT"),
            @JsonSubTypes.Type(value = Delete.class, name = "DELETE_DRAFT")})
    @Schema(name = "OfflineDraftCommand", oneOf = {Save.class, Delete.class}, discriminatorProperty = "type",
            discriminatorMapping = {@DiscriminatorMapping(value = "SAVE_DRAFT", schema = Save.class),
                    @DiscriminatorMapping(value = "DELETE_DRAFT", schema = Delete.class)})
    public sealed interface Command permits Save, Delete {
        Integer version();
        Long sequence();
        UUID commandId();
        Type type();
        UUID formItemId();
        Long expectedStateVersion();
        Long expectedDraftVersion();
    }

    @Schema(name = "OfflineSaveDraft")
    public record Save(@NotNull @Min(1) @Max(1) Integer version, @NotNull @Positive @Max(Long.MAX_VALUE - 1) Long sequence,
                       @NotNull UUID commandId, @NotNull UUID formItemId, @NotNull @Min(0) Long expectedStateVersion,
                       @NotNull @Min(0) @Max(Long.MAX_VALUE - 1) Long expectedDraftVersion,
                       @NotNull @Valid @Schema(oneOf = {AcceptResponseRequest.Single.class, AcceptResponseRequest.Multiple.class,
                               AcceptResponseRequest.Truth.class, AcceptResponseRequest.Ordering.class, AcceptResponseRequest.Gaps.class,
                               AcceptResponseRequest.Open.class, AcceptResponseRequest.Matching.class, AcceptResponseRequest.Compliance.class})
                       AcceptResponseRequest.Response response) implements Command {
        @JsonProperty("type") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "SAVE_DRAFT")
        public Type type() { return Type.SAVE_DRAFT; }

        @Override public String toString() { return "OfflineSaveDraft[redacted]"; }
    }

    @Schema(name = "OfflineDeleteDraft")
    public record Delete(@NotNull @Min(1) @Max(1) Integer version, @NotNull @Positive @Max(Long.MAX_VALUE - 1) Long sequence,
                         @NotNull UUID commandId, @NotNull UUID formItemId, @NotNull @Min(0) Long expectedStateVersion,
                         @NotNull @Min(0) @Max(Long.MAX_VALUE - 1) Long expectedDraftVersion) implements Command {
        @JsonProperty("type") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "DELETE_DRAFT")
        public Type type() { return Type.DELETE_DRAFT; }

        @Override public String toString() { return "OfflineDeleteDraft[redacted]"; }
    }

    @Override public String toString() { return "OfflineDraftReplayRequest[redacted]"; }
}
