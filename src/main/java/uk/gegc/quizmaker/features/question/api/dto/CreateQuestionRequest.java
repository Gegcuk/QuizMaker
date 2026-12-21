package uk.gegc.quizmaker.features.question.api.dto;

import uk.gegc.quizmaker.features.question.application.QuestionContracts;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
@Schema(
        name = "CreateQuestionRequest",
        description = "Payload for creating a new question"
)
@Getter
@Setter
@NoArgsConstructor
public class CreateQuestionRequest implements QuestionContentRequest {

    @Schema(description = "Type of the question", requiredMode = Schema.RequiredMode.REQUIRED, example = "TRUE_FALSE")
    @NotNull(message = "Type must not be null")
    private QuestionType type;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonSetter(nulls = Nulls.FAIL)
    @Schema(description = "Legacy difficulty. When supplied with difficultyLevel, both must agree. If both are omitted, the grade is 3.", example = "EASY")
    private Difficulty difficulty;

    @Valid
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonSetter(nulls = Nulls.FAIL)
    @Schema(description = "Exact numeric question difficulty.", example = "{\"scaleVersion\":\"difficulty-scale/v1\",\"grade\":5}")
    private DifficultyLevelInput difficultyLevel;

    @Schema(
            description = "Question text",
            requiredMode = Schema.RequiredMode.REQUIRED,
            example = "What is the capital of France?"
    )
    @NotBlank(message = "Question text must not be blank")
    @Size(min = 3, max = 1000, message = "Question text length must be between 3 and 1000 characters")
    private String questionText;

    @Schema(
            description = """
                    Content JSON specific to the question type.
                    
                    Structure varies by question type and is validated at runtime.
                    
                    📖 To see the exact schema and examples for each type:
                       GET /api/v1/questions/schemas
                       GET /api/v1/questions/schemas/{questionType}
                    
                    Example for MCQ_SINGLE:
                    {
                      "options": [
                        {"id": "a", "text": "Option A", "correct": false},
                        {"id": "b", "text": "Option B", "correct": true},
                        {"id": "c", "text": "Option C", "correct": false},
                        {"id": "d", "text": "Option D", "correct": false}
                      ]
                    }
                    """,
            requiredMode = Schema.RequiredMode.REQUIRED,
            type = "object"
    )
    @NotNull(message = "Content must not be null")
    private JsonNode content;

    @Schema(description = "Optional hint for the question", example = "Think of the Eiffel Tower")
    @Size(max = 500, message = "Hint length must be less than 500 characters")
    private String hint;

    @Schema(description = "Optional explanation for the answer", example = "Paris is the capital of France.")
    @Size(max = 2000, message = "Explanation must be less than 2000 characters")
    private String explanation;

    @Schema(
            description = "Optional URL for an attachment",
            example = "http://example.com/image.png"
    )
    @Size(max = 2048, message = "URL length is limited by 2048 characters")
    private String attachmentUrl;

    @Schema(
            description = "Optional media asset id for an attachment",
            example = "3fa85f64-5717-4562-b3fc-2c963f66afa6"
    )
    private UUID attachmentAssetId;

    @Schema(
            description = "List of quiz IDs to associate this question with",
            example = "[\"3fa85f64-5717-4562-b3fc-2c963f66afa6\"]"
    )
    private List<UUID> quizIds = new ArrayList<>();

    @Schema(
            description = "List of tag IDs to associate this question with",
            example = "[\"3fa85f64-5717-4562-b3fc-2c963f66afb7\"]"
    )
    private List<UUID> tagIds = new ArrayList<>();

    public CreateQuestionRequest(QuestionType type, Difficulty difficulty, String questionText, JsonNode content,
                                 String hint, String explanation, String attachmentUrl, UUID attachmentAssetId,
                                 List<UUID> quizIds, List<UUID> tagIds) {
        this.type = type;
        this.difficulty = difficulty;
        this.questionText = questionText;
        this.content = content;
        this.hint = hint;
        this.explanation = explanation;
        this.attachmentUrl = attachmentUrl;
        this.attachmentAssetId = attachmentAssetId;
        this.quizIds = quizIds;
        this.tagIds = tagIds;
    }
    /** Optional wire metadata; absence is the legacy v1 contract. */
    @com.fasterxml.jackson.annotation.JsonSetter("contractVersion")
    public void acceptContractVersion(com.fasterxml.jackson.databind.JsonNode version) {
        QuestionContracts.requireVersion(version);
    }

}
