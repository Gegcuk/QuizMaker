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

    @Schema(name = "CreateFlashcardDeckRequest")
    record CreateDeck(@NotNull UUID commandId,
                      @NotBlank @Schema(maxLength = TITLE_MAX, example = "Anatomy") String title) {
        @Override public String toString() { return "CreateFlashcardDeck"; }
    }

    @Schema(name = "RenameFlashcardDeckRequest")
    record RenameDeck(@NotNull UUID commandId, @NotNull @Positive Long expectedVersion,
                      @NotBlank @Schema(maxLength = TITLE_MAX, example = "Cardiovascular anatomy") String title) {
        @Override public String toString() { return "RenameFlashcardDeck"; }
    }

    @Schema(name = "FlashcardVersionCommand")
    record ChangeVersion(@NotNull UUID commandId, @NotNull @Positive Long expectedVersion) {}

    @Schema(name = "SaveFlashcardRequest")
    record SaveCard(@NotNull UUID commandId, @NotNull @Positive Long expectedVersion,
                    @NotNull @Valid CardContent content) {}

    @Schema(name = "FlashcardContentInput")
    record CardContent(
            @NotBlank @Schema(maxLength = SIDE_MAX, example = "Where does the right ventricle pump blood?") String front,
            @NotBlank @Schema(maxLength = SIDE_MAX, example = "To the lungs through the pulmonary artery.") String back,
            @Schema(maxLength = HINT_MAX, types = {"string", "null"}, description = "Optional plain text. Omit or use null to clear it.") String hint) {
        Text toText() { return new Text(front, back, hint); }
        @Override public String toString() { return "FlashcardContent"; }
    }

    @Schema(name = "MoveFlashcardRequest")
    record MoveCard(@NotNull UUID commandId, @NotNull @Positive Long expectedVersion,
                    @NotNull @Positive Integer position) {}
}
