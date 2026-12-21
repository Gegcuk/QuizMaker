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
import lombok.Setter;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.util.List;
import java.util.UUID;

@com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
@Schema(
        name = "UpdateQuestionRequest",
        description = "Payload for updating an existing question"
)
@Getter
@Setter
public class UpdateQuestionRequest implements QuestionContentRequest {

    @Schema(description = "Type of the question", requiredMode = Schema.RequiredMode.REQUIRED, example = "OPEN")
    @NotNull(message = "Type must not be null")
    private QuestionType type;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonSetter(nulls = Nulls.FAIL)
    @Schema(description = "Legacy difficulty. Repeating the displayed value preserves the exact grade. Changing the legacy category for grade 1 or 5 requires difficultyLevel.", example = "HARD")
    private Difficulty difficulty;

    @Valid
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonSetter(nulls = Nulls.FAIL)
    @Schema(description = "Exact numeric difficulty. Omit both difficulty fields to keep the saved grade.", example = "{\"scaleVersion\":\"difficulty-scale/v1\",\"grade\":2}")
    private DifficultyLevelInput difficultyLevel;

    @Schema(
            description = "Question text",
            requiredMode = Schema.RequiredMode.REQUIRED,
            example = "Explain the theory of relativity"
    )
    @NotBlank(message = "Question text must not be blank")
    @Size(min = 3, max = 1000, message = "Question text length must be between 3 and 1000 characters")
    private String questionText;

    @Schema(
            description = "Content JSON specific to the question type",
            requiredMode = Schema.RequiredMode.REQUIRED,
            type = "object"
    )
    @NotNull(message = "Content must not be null")
    private JsonNode content;

    @Schema(description = "Optional hint for the question", example = "Consider E=mc^2")
    @Size(max = 500, message = "Hint length must be less than 500 characters")
    private String hint;

    @Schema(description = "Optional explanation for the answer", example = "Mass–energy equivalence")
    @Size(max = 2000, message = "Explanation must be less than 2000 characters")
    private String explanation;

    @Schema(
            description = "Optional URL for an attachment",
            example = "http://example.com/figure.png"
    )
    @Size(max = 2048, message = "URL length is limited by 2048 characters")
    private String attachmentUrl;

    @Schema(
            description = "Optional media asset id for an attachment",
            example = "3fa85f64-5717-4562-b3fc-2c963f66afa6"
    )
    private UUID attachmentAssetId;

    @Schema(
            description = "Set to true to clear the attachment, false or null to leave unchanged",
            example = "false"
    )
    private Boolean clearAttachment = false;

    @Schema(
            description = "List of quiz IDs to re-associate this question with",
            example = "[\"3fa85f64-5717-4562-b3fc-2c963f66afa6\"]"
    )
    private List<UUID> quizIds;

    @Schema(
            description = "List of tag IDs to re-associate this question with",
            example = "[\"3fa85f64-5717-4562-b3fc-2c963f66afb7\"]"
    )
    private List<UUID> tagIds;
    /** Optional wire metadata; absence is the legacy v1 contract. */
    @com.fasterxml.jackson.annotation.JsonSetter("contractVersion")
    public void acceptContractVersion(com.fasterxml.jackson.databind.JsonNode version) {
        QuestionContracts.requireVersion(version);
    }

}
