package uk.gegc.quizmaker.features.quiz.api.dto;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import uk.gegc.quizmaker.features.quiz.application.QuizSectionAuthoring;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent;

import java.util.List;
import java.util.UUID;

@Schema(name = "PublishSectionedQuizRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record PublishSectionedQuizRequest(
        @NotNull @Schema(description = "New revision UUID and publication identity. Reuse it only with identical inputs.")
        UUID revisionId,
        @NotNull @Schema(description = "Exact flat publication of this quiz that supplies immutable question revisions.")
        UUID baseRevisionId,
        @NotEmpty @Schema(description = "Sections in authored order. Cover every question revision in the base exactly once.")
        List<@NotNull @Valid Section> sections) {

    public QuizSectionAuthoring.Publication command(UUID quizId) {
        return new QuizSectionAuthoring.Publication(quizId, revisionId, baseRevisionId, sections.stream()
                .map(section -> new QuizSectionAuthoring.Section(section.title(), section.instructions(),
                        section.questionRevisionIds(), section.cases().stream()
                        .map(block -> new QuizSectionAuthoring.Case(block.questionRevisionIds(), block.atomic(),
                                block.source().selection())).toList())).toList());
    }

    @Schema(name = "PublishQuizSection", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Section(@NotBlank @Size(max = 100) String title,
                          @Size(max = 1000) @Schema(types = {"string", "null"}) String instructions,
                          @NotEmpty @Schema(description = "Question revision IDs in authored order.")
                          List<@NotNull UUID> questionRevisionIds,
                          @NotNull @Schema(description = "Cases in authored order. Use an empty array for a section without cases.")
                          List<@NotNull @Valid Case> cases) {
        @Override public String toString() { return "PublishQuizSection[redacted]"; }
    }

    @Schema(name = "PublishQuizCase", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Case(@NotEmpty @Schema(description = "Ordered distinct members of this section. Each member belongs to at most one case.")
                       List<@NotNull UUID> questionRevisionIds,
                       @NotNull Boolean atomic,
                       @NotNull @Valid @Schema(oneOf = {Direct.class, Document.class}) Source source) {
        @Override public String toString() { return "PublishQuizCase[redacted]"; }
    }

    @Schema(name = "QuizCaseTextSource", discriminatorProperty = "kind",
            discriminatorMapping = {@DiscriminatorMapping(value = "DIRECT", schema = Direct.class),
                    @DiscriminatorMapping(value = "DOCUMENT", schema = Document.class)})
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "kind")
    @JsonSubTypes({@JsonSubTypes.Type(value = Direct.class, name = "DIRECT"),
            @JsonSubTypes.Type(value = Document.class, name = "DOCUMENT")})
    public sealed interface Source permits Direct, Document {
        @JsonProperty("kind") CaseContent.Kind kind();
        CaseContent.Source selection();
    }

    @Schema(name = "DirectQuizCaseText")
    public record Direct(@NotBlank @Size(max = CaseContent.TEXT_BYTES)
                         @Schema(description = "Literal passage, at most 32 KiB when encoded as UTF-8.") String text) implements Source {
        @Override @JsonProperty("kind") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "DIRECT")
        public CaseContent.Kind kind() { return CaseContent.Kind.DIRECT; }
        @Override public CaseContent.Source selection() { return new CaseContent.Direct(text); }
        @Override public String toString() { return "DirectQuizCaseText[redacted]"; }
    }

    @Schema(name = "DocumentQuizCaseText")
    public record Document(@NotNull @Schema(description = "Saved normalized document owned by the authenticated caller.") UUID documentId,
                           @NotNull @PositiveOrZero
                           @Schema(description = "Expected saved document version, including zero.") Long sourceVersion,
                           @NotEmpty @Size(max = CaseContent.RANGE_LIMIT)
                           @Schema(description = "Nonoverlapping half-open UTF-16 ranges, joined in the supplied order by a blank line.")
                           List<@NotNull @Valid Range> ranges) implements Source {
        @Override @JsonProperty("kind") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "DOCUMENT")
        public CaseContent.Kind kind() { return CaseContent.Kind.DOCUMENT; }
        @Override public CaseContent.Source selection() {
            return new CaseContent.Document(documentId, sourceVersion,
                    ranges.stream().map(range -> new CaseContent.Range(range.start(), range.end())).toList());
        }

        @Override public String toString() { return "DocumentQuizCaseText[redacted]"; }
    }

    @Schema(name = "QuizCaseDocumentRange", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Range(@NotNull @PositiveOrZero Integer start, @NotNull @Positive Integer end) { }

    @Override public String toString() { return "PublishSectionedQuizRequest[redacted]"; }
}
