package uk.gegc.quizmaker.features.question.api.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;

import java.io.IOException;

@Schema(name = "DifficultyLevelInput", requiredProperties = {"scaleVersion", "grade"})
public record DifficultyLevelInput(
        @NotNull @Pattern(regexp = "difficulty-scale/v1")
        @Schema(allowableValues = DifficultyLevel.V1, example = DifficultyLevel.V1) String scaleVersion,
        @NotNull @Min(1) @Max(5)
        @Schema(example = "5") @JsonDeserialize(using = GradeDeserializer.class) Integer grade) {

    static final class GradeDeserializer extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_NUMBER_INT)) {
                return context.reportInputMismatch(Integer.class, "Difficulty grade must be a JSON integer");
            }
            return parser.getIntValue();
        }
    }
}
