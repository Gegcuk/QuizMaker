package uk.gegc.quizmaker.features.attempt.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseInput;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;

@Schema(name = "ParticipantAnswerSemantics",
        description = "Presentation metadata keyed by the enclosing form item ID. Use questionText and the visible option texts as labels.")
public record ParticipantAnswerSemantics(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int version,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Stable instruction code for client localization. It does not grant permission to answer.")
        ResponseInput instruction,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Stable control code corresponding to the field inside the v2 response payload.")
        ResponseInput.Field responseField,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Availability of the saved questionText label.")
        LabelAvailability labelAvailability,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Stable IDs of visible options or statements without a saved text label, including image-only choices.")
        List<UUID> optionsWithoutLabels) {

    public enum LabelAvailability { AVAILABLE, UNAVAILABLE }

    public ParticipantAnswerSemantics {
        optionsWithoutLabels = List.copyOf(optionsWithoutLabels);
    }

    static ParticipantAnswerSemantics from(QuestionType type, String questionText, AttemptFormResponse.Content content) {
        var input = ResponseInput.forType(type);
        if (input == null) return null;
        return new ParticipantAnswerSemantics(1, input, input.field(),
                hasLabel(questionText) ? LabelAvailability.AVAILABLE : LabelAvailability.UNAVAILABLE, unlabeledOptions(content));
    }

    private static List<UUID> unlabeledOptions(AttemptFormResponse.Content content) {
        if (content instanceof AttemptFormResponse.Choices choice)
            return unlabeled(choice.options(), AttemptFormResponse.Option::id, AttemptFormResponse.Option::text);
        if (content instanceof AttemptFormResponse.FillGap gap)
            return unlabeled(gap.options(), AttemptFormResponse.Option::id, AttemptFormResponse.Option::text);
        if (content instanceof AttemptFormResponse.Ordering order)
            return unlabeled(order.items(), AttemptFormResponse.Option::id, AttemptFormResponse.Option::text);
        if (content instanceof AttemptFormResponse.Matching matching)
            return unlabeled(java.util.stream.Stream.concat(matching.left().stream(), matching.right().stream()).toList(),
                    AttemptFormResponse.MatchingOption::id, AttemptFormResponse.MatchingOption::text);
        if (content instanceof AttemptFormResponse.Compliance compliance)
            return unlabeled(compliance.statements(), AttemptFormResponse.ComplianceStatement::id,
                    AttemptFormResponse.ComplianceStatement::text);
        return List.of();
    }

    private static <T> List<UUID> unlabeled(List<T> options, Function<T, UUID> id, Function<T, String> label) {
        return options.stream().filter(option -> !hasLabel(label.apply(option))).map(id).sorted().toList();
    }

    private static boolean hasLabel(String text) {
        return text != null && text.codePoints().anyMatch(point ->
                !Character.isWhitespace(point) && !Character.isSpaceChar(point));
    }

    @Override public String toString() {
        return "ParticipantAnswerSemantics[instruction=" + instruction + "]";
    }
}
