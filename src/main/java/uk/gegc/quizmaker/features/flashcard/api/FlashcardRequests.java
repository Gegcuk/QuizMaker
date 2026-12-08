package uk.gegc.quizmaker.features.flashcard.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.Text;

import java.util.UUID;

import static uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;

final class FlashcardRequests {
    private FlashcardRequests() {}

    @Schema(name = "CreateFlashcardDeckRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    record CreateDeck(@NotNull UUID commandId,
                      @NotBlank @Schema(maxLength = TITLE_MAX, example = "Anatomy") String title) {
        @Override public String toString() { return "CreateFlashcardDeck"; }
    }

    @Schema(name = "RenameFlashcardDeckRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    record RenameDeck(@NotNull UUID commandId, @NotNull @Positive @Schema(minimum = "1") Long expectedVersion,
                      @NotBlank @Schema(maxLength = TITLE_MAX, example = "Cardiovascular anatomy") String title) {
        @Override public String toString() { return "RenameFlashcardDeck"; }
    }

    @Schema(name = "FlashcardVersionCommand", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    record ChangeVersion(@NotNull UUID commandId, @NotNull @Positive @Schema(minimum = "1") Long expectedVersion) {}

    @Schema(name = "SaveFlashcardRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    record SaveCard(@NotNull UUID commandId, @NotNull @Positive @Schema(minimum = "1") Long expectedVersion,
                    @NotNull @Valid CardContent content) {}

    @Schema(name = "FlashcardContentInput", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    record CardContent(
            @NotBlank @Schema(maxLength = SIDE_MAX, example = "Where does the right ventricle pump blood?") String front,
            @NotBlank @Schema(maxLength = SIDE_MAX, example = "To the lungs through the pulmonary artery.") String back,
            @Schema(maxLength = HINT_MAX, types = {"string", "null"}, description = "Optional plain text. Omit or use null to clear it.") String hint) {
        Text toText() { return new Text(front, back, hint); }
        @Override public String toString() { return "FlashcardContent"; }
    }

    @Schema(name = "MoveFlashcardRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    record MoveCard(@NotNull UUID commandId, @NotNull @Positive @Schema(minimum = "1") Long expectedVersion,
                    @NotNull @Positive @Schema(minimum = "1") Integer position) {}
}
