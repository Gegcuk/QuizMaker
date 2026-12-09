package uk.gegc.quizmaker.features.live.api;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import uk.gegc.quizmaker.features.live.application.LiveCurrentQuestionService.Format;
import uk.gegc.quizmaker.features.live.application.LiveCurrentQuestionService.Question;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;

import java.util.List;
import java.util.UUID;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

public record LiveCurrentQuestion(@Schema(requiredMode = REQUIRED, minimum = "1") int roundNumber,
                                  @Schema(requiredMode = REQUIRED, minimum = "2") long roundVersion,
                                  @Schema(requiredMode = REQUIRED) UUID itemId,
                                  @Schema(requiredMode = REQUIRED) Format type,
                                  @Schema(requiredMode = REQUIRED, maxLength = 1000) String questionText,
                                  @Schema(requiredMode = REQUIRED) Content content) {
    static LiveCurrentQuestion from(Question question) {
        var content = switch (question.type()) {
            case TRUE_FALSE -> new TrueFalse();
            case OPEN -> new Open();
            case MCQ_SINGLE, MCQ_MULTI -> new Choices(options(((ParticipantContent.Choices) question.content()).options()));
            case FILL_GAP -> {
                var gaps = (ParticipantContent.FillGap) question.content();
                yield new FillGap(gaps.text(), gaps.gaps().stream().map(gap -> new Gap(gap.id())).toList(),
                        options(gaps.options()));
            }
            case COMPLIANCE -> {
                var compliance = (ParticipantContent.Compliance) question.content();
                yield new Compliance(compliance.statements().stream()
                        .map(statement -> new Option(statement.id(), statement.text())).toList());
            }
        };
        return new LiveCurrentQuestion(question.roundNumber(), question.roundVersion(), question.itemId(),
                question.type(), question.questionText(), content);
    }

    private static List<Option> options(List<ParticipantContent.Option> options) {
        return options.stream().map(option -> new Option(option.id(), option.text())).toList();
    }

    @Override public String toString() { return "LiveCurrentQuestion[redacted]"; }

    @Schema(name = "LiveCurrentQuestionContent", discriminatorProperty = "kind",
            oneOf = {Choices.class, TrueFalse.class, FillGap.class, Open.class, Compliance.class},
            discriminatorMapping = {
                    @DiscriminatorMapping(value = "CHOICES", schema = Choices.class),
                    @DiscriminatorMapping(value = "TRUE_FALSE", schema = TrueFalse.class),
                    @DiscriminatorMapping(value = "FILL_GAP", schema = FillGap.class),
                    @DiscriminatorMapping(value = "OPEN", schema = Open.class),
                    @DiscriminatorMapping(value = "COMPLIANCE", schema = Compliance.class)})
    public sealed interface Content permits Choices, TrueFalse, FillGap, Open, Compliance {
        @JsonProperty("kind") String kind();
    }

    @Schema(name = "LiveQuestionOption")
    public record Option(@Schema(requiredMode = REQUIRED) UUID id, @Schema(requiredMode = REQUIRED) String text) { }

    @Schema(name = "LiveQuestionGap")
    public record Gap(@Schema(requiredMode = REQUIRED, description = "Use as gapId in a FILL_GAP response.") int id) { }

    @Schema(name = "LiveQuestionChoices")
    public record Choices(@Schema(requiredMode = REQUIRED) List<Option> options) implements Content {
        @Override @Schema(requiredMode = REQUIRED, allowableValues = "CHOICES") public String kind() { return "CHOICES"; }
    }

    @Schema(name = "LiveQuestionTrueFalse")
    public record TrueFalse() implements Content {
        @Override @Schema(requiredMode = REQUIRED, allowableValues = "TRUE_FALSE") public String kind() { return "TRUE_FALSE"; }
    }

    @Schema(name = "LiveQuestionOpen")
    public record Open() implements Content {
        @Override @Schema(requiredMode = REQUIRED, allowableValues = "OPEN") public String kind() { return "OPEN"; }
    }

    @Schema(name = "LiveQuestionFillGap")
    public record FillGap(@Schema(requiredMode = REQUIRED) String text, @Schema(requiredMode = REQUIRED) List<Gap> gaps,
                          @Schema(requiredMode = REQUIRED, description = """
                                  Display choices. Submit the selected text as answer for the gap.
                                  The choice UUID is not an answer value.
                                  """) List<Option> options) implements Content {
        @Override @Schema(requiredMode = REQUIRED, allowableValues = "FILL_GAP") public String kind() { return "FILL_GAP"; }
    }

    @Schema(name = "LiveQuestionCompliance")
    public record Compliance(@Schema(requiredMode = REQUIRED) List<Option> statements) implements Content {
        @Override @Schema(requiredMode = REQUIRED, allowableValues = "COMPLIANCE") public String kind() { return "COMPLIANCE"; }
    }
}
