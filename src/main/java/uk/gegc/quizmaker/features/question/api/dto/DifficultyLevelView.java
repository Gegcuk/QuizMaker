package uk.gegc.quizmaker.features.question.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;

@Schema(name = "DifficultyLevelView", requiredProperties = {"scaleVersion", "grade", "label", "provenance"})
public record DifficultyLevelView(
        @Schema(example = DifficultyLevel.V1) String scaleVersion,
        @Schema(minimum = "1", maximum = "5", example = "5") int grade,
        @Schema(example = "Very Hard") String label,
        @Schema(description = "Recorded numeric grade or a projection of an original three-value difficulty.")
        Provenance provenance) {

    public enum Provenance { RECORDED, LEGACY_ENUM }

    public static DifficultyLevelView from(Difficulty legacy, DifficultyLevel recorded) {
        var level = recorded == null ? DifficultyLevel.fromLegacy(legacy) : recorded;
        return new DifficultyLevelView(level.scaleVersion(), level.grade(), level.label(),
                recorded == null ? Provenance.LEGACY_ENUM : Provenance.RECORDED);
    }
}
