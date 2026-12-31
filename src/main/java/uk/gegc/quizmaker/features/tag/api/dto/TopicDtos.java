package uk.gegc.quizmaker.features.tag.api.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.Kind;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

public final class TopicDtos {
    private TopicDtos() { }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, example = """
            {"scope":"PERSONAL_AUTHOR","name":"Java","commandId":"0f132874-5ab3-4c32-93a5-9c4f2290ee74"}
            """)
    public record CreateTopicRequest(@NotNull @JsonDeserialize(using = ScopeKind.class) Kind scope,
            @Schema(nullable = true, description = "Required for GROUP or ORGANIZATION. Omit for PERSONAL_AUTHOR.") UUID scopeId,
            @NotBlank @Size(max = 50) @JsonDeserialize(using = Name.class) @Schema(example = "Java") String name, @NotNull UUID commandId) {
        @Override public String toString() { return "CreateTopicRequest[redacted]"; }
    }
    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, example = """
            {"expectedVersion":1,"name":"Java basics"}
            """)
    public record RenameTopicRequest(@NotNull @Positive @JsonDeserialize(using = Version.class) Long expectedVersion,
                                     @NotBlank @Size(max = 50) @JsonDeserialize(using = Name.class) @Schema(example = "Java basics") String name) {
        @Override public String toString() { return "RenameTopicRequest[redacted]"; }
    }
    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, example = """
            {"expectedVersion":2}
            """)
    public record RetireTopicRequest(@NotNull @Positive @JsonDeserialize(using = Version.class) Long expectedVersion) {
        @Override public String toString() { return "RetireTopicRequest[redacted]"; }
    }
    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE, example = """
            {"expectedTopicIds":[],"topicIds":["544e5bf2-c4c4-4c71-85ee-baa40c263b70"]}
            """)
    public record ReplaceQuestionTopicsRequest(@NotNull @Size(max = 50) List<@NotNull UUID> expectedTopicIds,
                                               @NotNull @Size(max = 50) List<@NotNull UUID> topicIds) {
        @Override public String toString() { return "ReplaceQuestionTopicsRequest[redacted]"; }
    }
    public record CreatedTopic(UUID topicId) {
        @Override public String toString() { return "CreatedTopic[redacted]"; }
    }
    public record TopicResponse(UUID topicId, Kind scope, @Schema(nullable = true) UUID scopeId,
                                String name, long version, boolean retired) {
        @Override public String toString() { return "TopicResponse[redacted]"; }
        public static TopicResponse from(TopicTag tag) {
            var scope = tag.scope();
            return new TopicResponse(tag.id(), scope.kind(), scope.kind() == Kind.PERSONAL_AUTHOR ? null : scope.id(),
                    tag.name(), tag.version(), tag.retired());
        }
    }
    public record TopicPage(List<TopicResponse> items, int page, int size) {
        @Override public String toString() { return "TopicPage[redacted]"; }
    }
    public record QuestionTopicsResponse(List<TopicResponse> items) {
        @Override public String toString() { return "QuestionTopicsResponse[redacted]"; }
    }

    // Reject JSON coercion, especially truncated fractional versions and ordinal scope values.
    static class Version extends JsonDeserializer<Long> {
        @Override public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) return (Long) context.handleUnexpectedToken(Long.class, parser);
            return parser.getLongValue();
        }
    }

    static class ScopeKind extends JsonDeserializer<Kind> {
        @Override public Kind deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) return (Kind) context.handleUnexpectedToken(Kind.class, parser);
            try { return Kind.valueOf(parser.getText()); }
            catch (IllegalArgumentException invalid) { return context.reportInputMismatch(Kind.class, "Invalid scope"); }
        }
    }

    static class Name extends JsonDeserializer<String> {
        @Override public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) return (String) context.handleUnexpectedToken(String.class, parser);
            return parser.getText();
        }
    }
}
