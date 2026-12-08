package uk.gegc.quizmaker.features.flashcard.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import uk.gegc.quizmaker.features.flashcard.application.FlashcardService;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;

import java.util.UUID;

import static uk.gegc.quizmaker.features.flashcard.api.FlashcardRequests.*;
import static uk.gegc.quizmaker.features.flashcard.domain.Flashcards.PAGE_MAX;

@RestController
@RequestMapping(value = "/api/v1/flashcards", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Flashcards", description = "Online-only private authoring for authenticated active owners.")
@SecurityRequirement(name = "bearerAuth")
@ApiResponse(responseCode = "200", description = "Private flashcard response", useReturnTypeSchema = true)
@ApiResponse(responseCode = "400", description = "Invalid input or page parameters", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401", description = "Authentication required", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "Resource unavailable or outside the caller's ownership", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "409", description = "Changed command replay, stale version, or conflicting deck state", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "503", description = "Flashcard data temporarily unavailable", content = @Content(
        mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE, schema = @Schema(implementation = ProblemDetail.class)))
public class FlashcardController {
    private static final String MUTATION = "Owner only. Repeat the same commandId and body to recover the original "
            + "acknowledgement. A commandId reused with different input conflicts. Changes to existing resources require the current version.";

    private final FlashcardService flashcards;

    public FlashcardController(FlashcardService flashcards) {
        this.flashcards = flashcards;
    }

    @GetMapping("/decks")
    @Operation(operationId = "listFlashcardDecks", summary = "List private decks",
            description = "Ascending deck ID. Pass next as after. Set archived=true to list read-only archived decks.")
    public ResponseEntity<DeckPage> decks(@RequestParam(defaultValue = "false") boolean archived,
            @RequestParam(required = false) UUID after, @RequestParam(defaultValue = "20") @Min(1) @Max(PAGE_MAX) int limit) {
        return privateResponse(flashcards.decks(archived, after, limit));
    }

    @GetMapping("/decks/{deckId}")
    @Operation(operationId = "readFlashcardDeck", summary = "Read an owned deck, including an archived deck")
    public ResponseEntity<Deck> deck(@PathVariable UUID deckId) {
        return privateResponse(flashcards.deck(deckId));
    }

    @GetMapping("/cards")
    @Operation(operationId = "listFlashcards", summary = "List owned cards, including detached cards",
            description = "Current revisions in ascending card ID order. Pass next as after.")
    public ResponseEntity<CardPage> cards(@RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "20") @Min(1) @Max(PAGE_MAX) int limit) {
        return privateResponse(flashcards.cards(after, limit));
    }

    @GetMapping("/cards/{cardId}")
    @Operation(operationId = "readFlashcard", summary = "Read an owned card",
            description = "Omit version for the current revision. An exact positive version reads immutable historical text.")
    public ResponseEntity<Card> card(@PathVariable UUID cardId, @RequestParam(required = false) @Min(1) Long version) {
        return privateResponse(flashcards.card(cardId, version));
    }

    @GetMapping("/decks/{deckId}/cards")
    @Operation(operationId = "listFlashcardDeckCards", summary = "Read a deck's cards in authored order",
            description = "Cards use current text. For continuation send nextPosition as afterPosition together with "
                    + "deckVersion. If the deck version changes, restart from the first page.")
    public ResponseEntity<EntryPage> entries(@PathVariable UUID deckId, @RequestParam(required = false) @Min(1) Integer afterPosition,
            @RequestParam(required = false) @Min(1) Long deckVersion, @RequestParam(defaultValue = "20") @Min(1) @Max(PAGE_MAX) int limit) {
        return privateResponse(flashcards.entries(deckId, afterPosition, deckVersion, limit));
    }

    @PostMapping("/decks")
    @Operation(operationId = "createFlashcardDeck", summary = "Create a private deck", description = MUTATION)
    public ResponseEntity<Receipt> createDeck(@Valid @RequestBody CreateDeck request) {
        return privateResponse(flashcards.createDeck(request.commandId(), request.title()));
    }

    @PatchMapping("/decks/{deckId}")
    @Operation(operationId = "renameFlashcardDeck", summary = "Rename an active deck", description = MUTATION)
    public ResponseEntity<Receipt> rename(@PathVariable UUID deckId, @Valid @RequestBody RenameDeck request) {
        return privateResponse(flashcards.renameDeck(request.commandId(), deckId, request.expectedVersion(), request.title()));
    }

    @PostMapping("/decks/{deckId}/archive")
    @Operation(operationId = "archiveFlashcardDeck", summary = "Archive an active deck", description = MUTATION
            + " Archived deck details and attachments remain readable. Cards are independent and can still belong to other decks.")
    public ResponseEntity<Receipt> archive(@PathVariable UUID deckId, @Valid @RequestBody ChangeVersion request) {
        return privateResponse(flashcards.archive(request.commandId(), deckId, request.expectedVersion()));
    }

    @PostMapping("/decks/{deckId}/cards")
    @Operation(operationId = "createFlashcard", summary = "Create a card and attach it at the end of a deck",
            description = MUTATION + " expectedVersion is the deck version.")
    public ResponseEntity<Receipt> createCard(@PathVariable UUID deckId, @Valid @RequestBody SaveCard request) {
        return privateResponse(flashcards.createCard(request.commandId(), deckId, request.expectedVersion(), request.content().toText()));
    }

    @PutMapping("/cards/{cardId}")
    @Operation(operationId = "editFlashcard", summary = "Save a new immutable card revision",
            description = MUTATION + " expectedVersion is the card version. Deck views use the new current revision, including archived deck views.")
    public ResponseEntity<Receipt> edit(@PathVariable UUID cardId, @Valid @RequestBody SaveCard request) {
        return privateResponse(flashcards.editCard(request.commandId(), cardId, request.expectedVersion(), request.content().toText()));
    }

    @PostMapping("/decks/{deckId}/cards/{cardId}/attach")
    @Operation(operationId = "attachFlashcard", summary = "Attach an existing owned card to the end of a deck",
            description = MUTATION + " expectedVersion is the deck version. A card can appear once per owned deck.")
    public ResponseEntity<Receipt> attach(@PathVariable UUID deckId, @PathVariable UUID cardId, @Valid @RequestBody ChangeVersion request) {
        return privateResponse(flashcards.attach(request.commandId(), deckId, request.expectedVersion(), cardId));
    }

    @PostMapping("/decks/{deckId}/cards/{cardId}/detach")
    @Operation(operationId = "detachFlashcard", summary = "Remove an attachment from one deck", description = MUTATION
            + " expectedVersion is the deck version. The card and all its versions remain in the owner's library.")
    public ResponseEntity<Receipt> detach(@PathVariable UUID deckId, @PathVariable UUID cardId, @Valid @RequestBody ChangeVersion request) {
        return privateResponse(flashcards.detach(request.commandId(), deckId, request.expectedVersion(), cardId));
    }

    @PostMapping("/decks/{deckId}/cards/{cardId}/move")
    @Operation(operationId = "moveFlashcard", summary = "Move an attached card to a one-based position",
            description = MUTATION + " expectedVersion is the deck version. The intervening cards shift in order.")
    public ResponseEntity<Receipt> move(@PathVariable UUID deckId, @PathVariable UUID cardId, @Valid @RequestBody MoveCard request) {
        return privateResponse(flashcards.move(request.commandId(), deckId, request.expectedVersion(), cardId, request.position()));
    }

    private static <T> ResponseEntity<T> privateResponse(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(value);
    }
}
