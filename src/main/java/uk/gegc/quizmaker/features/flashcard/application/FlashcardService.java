package uk.gegc.quizmaker.features.flashcard.application;

import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;

import java.util.UUID;

public interface FlashcardService {
    DeckPage decks(boolean archived, UUID after, int limit);
    Deck deck(UUID deckId);
    CardPage cards(UUID after, int limit);
    Card card(UUID cardId, Long version);
    EntryPage entries(UUID deckId, Integer afterPosition, Long deckVersion, int limit);

    Receipt createDeck(UUID command, String title);
    Receipt renameDeck(UUID command, UUID deckId, long expectedVersion, String title);
    Receipt archive(UUID command, UUID deckId, long expectedVersion);
    Receipt createCard(UUID command, UUID deckId, long expectedVersion, Text text);
    Receipt editCard(UUID command, UUID cardId, long expectedVersion, Text text);
    Receipt attach(UUID command, UUID deckId, long expectedVersion, UUID cardId);
    Receipt detach(UUID command, UUID deckId, long expectedVersion, UUID cardId);
    Receipt move(UUID command, UUID deckId, long expectedVersion, UUID cardId, int position);
}
