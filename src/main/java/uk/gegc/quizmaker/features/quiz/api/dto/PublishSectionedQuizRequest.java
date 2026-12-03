package uk.gegc.quizmaker.features.quiz.api.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.hibernate.validator.constraints.CodePointLength;
import uk.gegc.quizmaker.features.quiz.application.QuizSectionAuthoring;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection.INSTRUCTIONS_CODE_POINTS;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection.TITLE_CODE_POINTS;

@Schema(name = "PublishSectionedQuizRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record PublishSectionedQuizRequest(
        @NotNull @Schema(description = "New revision UUID and publication identity. Reuse it only with identical inputs.")
        UUID revisionId,
        @NotNull @Schema(description = "Exact flat publication of this quiz that supplies immutable question revisions.")
        UUID baseRevisionId,
        @NotEmpty @Schema(description = "Sections in authored order. Cover every question revision in the base exactly once.")
        List<@NotNull @Valid Section> sections) {

    // Mirror Hibernate @NotBlank (trim) and the domain's String.isBlank() in an ECMA-262 pattern.
    private static final String NON_BLANK_TEXT = "^(?=[\\s\\S]*[^\\u0000-\\u0020])[\\s\\S]*"
            + "[^\\u0009-\\u000D\\u001C-\\u0020\\u1680\\u2000-\\u2006\\u2008-\\u200A\\u2028\\u2029\\u205F\\u3000]";

    public QuizSectionAuthoring.Publication command(UUID quizId) {
        return new QuizSectionAuthoring.Publication(quizId, revisionId, baseRevisionId, sections.stream()
                .map(section -> new QuizSectionAuthoring.Section(section.title(), section.instructions(),
                        section.questionRevisionIds(), section.cases().stream()
                        .map(block -> new QuizSectionAuthoring.Case(block.questionRevisionIds(), block.atomic(),
                                block.source().selection())).toList())).toList());
    }

    @Schema(name = "PublishQuizSection", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Section(@NotBlank @CodePointLength(max = TITLE_CODE_POINTS)
                          @Schema(minLength = 1, maxLength = TITLE_CODE_POINTS, pattern = NON_BLANK_TEXT,
                                  description = "Nonblank section title, up to 100 Unicode code points.") String title,
                          @CodePointLength(max = INSTRUCTIONS_CODE_POINTS)
                          @Schema(types = {"string", "null"}, maxLength = INSTRUCTIONS_CODE_POINTS,
                                  description = "Optional section instructions, up to 1000 Unicode code points.") String instructions,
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
                       @NotNull @Valid @JsonDeserialize(using = SourceDeserializer.class)
                       Source source) {
        @Override public String toString() { return "PublishQuizCase[redacted]"; }
    }

    @Schema(name = "QuizCaseTextSource", oneOf = {Direct.class, Document.class}, discriminatorProperty = "kind",
            discriminatorMapping = {@DiscriminatorMapping(value = "DIRECT", schema = Direct.class),
                    @DiscriminatorMapping(value = "DOCUMENT", schema = Document.class)})
    public record Source(@Valid @Schema(hidden = true) Direct direct, @Valid @Schema(hidden = true) Document document) {
        CaseContent.Source selection() {
            return direct != null ? direct.selection() : document.selection();
        }
    }

    @Schema(name = "DirectQuizCaseText", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Direct(@NotNull @Schema(allowableValues = "DIRECT") String kind,
                         @NotBlank @Size(min = 1, max = CaseContent.TEXT_BYTES)
                         @Schema(pattern = NON_BLANK_TEXT,
                                 description = "Nonblank literal passage, at most 32 KiB when encoded as UTF-8.") String text) {
        CaseContent.Direct selection() { return new CaseContent.Direct(text); }
        @Override public String toString() { return "DirectQuizCaseText[redacted]"; }
    }

    @Schema(name = "DocumentQuizCaseText", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Document(@NotNull @Schema(allowableValues = "DOCUMENT") String kind,
                           @NotNull @Schema(description = "Saved normalized document owned by the authenticated caller.") UUID documentId,
                           @NotNull @PositiveOrZero
                           @Schema(minimum = "0", description = "Expected saved document version, including zero.") Long sourceVersion,
                           @NotNull @Size(min = 1, max = CaseContent.RANGE_LIMIT)
                           @Schema(description = "Nonoverlapping half-open UTF-16 ranges, joined in the supplied order by a blank line.")
                           List<@NotNull @Valid Range> ranges) {
        CaseContent.Document selection() {
            return new CaseContent.Document(documentId, sourceVersion,
                    ranges.stream().map(range -> new CaseContent.Range(range.start(), range.end())).toList());
        }

        @Override public String toString() { return "DocumentQuizCaseText[redacted]"; }
    }

    @Schema(name = "QuizCaseDocumentRange", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Range(@NotNull @PositiveOrZero @Schema(minimum = "0") Integer start,
                        @NotNull @Positive @Schema(minimum = "1") Integer end) { }

    /** Dispatch locally so the OpenAPI variants have their own closed schemas, without inherited allOf fields. */
    static final class SourceDeserializer extends JsonDeserializer<Source> {
        @Override
        public Source deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            var source = context.readTree(parser);
            return switch (source.path("kind").asText("")) {
                case "DIRECT" -> new Source(context.readTreeAsValue(source, Direct.class), null);
                case "DOCUMENT" -> new Source(null, context.readTreeAsValue(source, Document.class));
                default -> context.reportInputMismatch(Source.class, "Expected DIRECT or DOCUMENT case source");
            };
        }
    }

    @Override public String toString() { return "PublishSectionedQuizRequest[redacted]"; }
}
