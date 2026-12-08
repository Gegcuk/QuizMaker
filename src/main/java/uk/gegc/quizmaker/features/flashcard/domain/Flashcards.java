package uk.gegc.quizmaker.features.flashcard.domain;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

public final class Flashcards {
    public static final int PAGE_MAX = 100;
    public static final int TITLE_MAX = 255;
    public static final int SIDE_MAX = 10_000;
    public static final int HINT_MAX = 2_000;

    private Flashcards() {}

    @Schema(name = "FlashcardDeck")
    public record Deck(UUID deckId, String title, long version, boolean archived) {
        @Override public String toString() { return "FlashcardDeck"; }
    }

    public record Text(String front, String back, String hint) {
        @Override public String toString() { return "FlashcardText"; }
    }

    @Schema(name = "Flashcard")
    public record Card(UUID cardId, long version, String front, String back, @Schema(types = {"string", "null"}) String hint) {
        @Override public String toString() { return "Flashcard"; }
    }

    @Schema(name = "FlashcardDeckEntry")
    public record Entry(int position, Card card) {}
    @Schema(name = "FlashcardDeckPage")
    public record DeckPage(List<Deck> items, @Schema(types = {"string", "null"}, format = "uuid") UUID next) {}
    @Schema(name = "FlashcardPage")
    public record CardPage(List<Card> items, @Schema(types = {"string", "null"}, format = "uuid") UUID next) {}
    @Schema(name = "FlashcardDeckEntryPage")
    public record EntryPage(long deckVersion, List<Entry> items, @Schema(types = {"integer", "null"}, format = "int32") Integer nextPosition) {}
    @Schema(name = "FlashcardCommandReceipt")
    public record Receipt(UUID commandId, @Schema(types = {"string", "null"}, format = "uuid") UUID deckId,
                          @Schema(types = {"integer", "null"}, format = "int64") Long deckVersion, @Schema(types = {"string", "null"}, format = "uuid") UUID cardId,
                          @Schema(types = {"integer", "null"}, format = "int64") Long cardVersion) {}

    public static final class Failure extends RuntimeException {
        public enum Reason { INVALID, MISSING, CONFLICT, UNAVAILABLE }

        private final Reason reason;

        public Failure(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Reason reason() { return reason; }
    }
}
