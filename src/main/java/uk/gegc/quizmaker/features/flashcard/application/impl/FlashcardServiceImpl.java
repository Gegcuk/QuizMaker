package uk.gegc.quizmaker.features.flashcard.application.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.dao.DataAccessException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.flashcard.application.FlashcardService;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;
import uk.gegc.quizmaker.features.flashcard.infra.FlashcardStore;
import uk.gegc.quizmaker.features.flashcard.infra.FlashcardStore.Lock;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;
import static uk.gegc.quizmaker.features.flashcard.domain.Flashcards.Failure.Reason.*;

@Service
@PreAuthorize("isAuthenticated()")
public class FlashcardServiceImpl implements FlashcardService {
    private final FlashcardStore store;
    private final AuthenticatedUserLookup users;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final TransactionTemplate transaction;

    public FlashcardServiceImpl(FlashcardStore store, AuthenticatedUserLookup users, ObjectMapper json,
                                MeterRegistry metrics, PlatformTransactionManager manager) {
        this.store = store;
        this.users = users;
        this.json = json;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public DeckPage decks(boolean archived, UUID after, int limit) {
        return run("list_decks", owner -> {
            var items = page(store.decks(owner, archived, after, pageFetch(limit)), limit);
            return new DeckPage(items.rows(), items.next(Deck::deckId));
        });
    }

    @Override
    public Deck deck(UUID id) {
        return run("read_deck", owner -> present(store.deck(owner, id, Lock.NONE)));
    }

    @Override
    public CardPage cards(UUID after, int limit) {
        return run("list_cards", owner -> {
            var items = page(store.cards(owner, after, pageFetch(limit)), limit);
            return new CardPage(items.rows(), items.next(Card::cardId));
        });
    }

    @Override
    public Card card(UUID id, Long version) {
        require(version == null || version > 0, INVALID);
        return run("read_card", owner -> present(store.card(owner, id, version)));
    }

    @Override
    public EntryPage entries(UUID id, Integer after, Long version, int limit) {
        require((after == null && version == null) || (after != null && after > 0 && version != null && version > 0), INVALID);
        return run("list_entries", owner -> {
            Deck deck = present(store.deck(owner, id, Lock.READ));
            require(version == null || version == deck.version(), CONFLICT);
            var items = page(store.entries(id, after == null ? 0 : after, pageFetch(limit)), limit);
            return new EntryPage(deck.version(), items.rows(), items.next(Entry::position));
        });
    }

    @Override
    public Receipt createDeck(UUID command, String title) {
        text(title, TITLE_MAX, true);
        return mutate("create_deck", command, null, null, owner -> {
            UUID id = UUID.randomUUID();
            store.insertDeck(owner, id, title);
            return new Receipt(command, id, 1L, null, null);
        }, title);
    }

    @Override
    public Receipt renameDeck(UUID command, UUID id, long expected, String title) {
        text(title, TITLE_MAX, true);
        return mutate("rename_deck", command, id, null, owner -> {
            Deck deck = editable(owner, id, expected);
            store.updateDeck(id, title, deck.version() + 1, false);
            return deckReceipt(command, deck, null, null);
        }, expected, title);
    }

    @Override
    public Receipt archive(UUID command, UUID id, long expected) {
        return mutate("archive_deck", command, id, null, owner -> {
            Deck deck = editable(owner, id, expected);
            store.updateDeck(id, deck.title(), deck.version() + 1, true);
            return deckReceipt(command, deck, null, null);
        }, expected);
    }

    @Override
    public Receipt createCard(UUID command, UUID deckId, long expected, Text content) {
        validate(content);
        return mutate("create_card", command, deckId, null, owner -> {
            Deck deck = editable(owner, deckId, expected);
            UUID card = UUID.randomUUID();
            store.insertCard(owner, card);
            store.insertRevision(card, 1L, content);
            store.add(owner, deckId, card, nextPosition(deckId));
            return updateOrder(command, deck, card, 1L);
        }, expected, content.front(), content.back(), content.hint());
    }

    @Override
    public Receipt editCard(UUID command, UUID card, long expected, Text content) {
        validate(content);
        return mutate("edit_card", command, null, card, owner -> {
            long current = present(store.cardVersion(owner, card, true));
            require(current == expected && current < Long.MAX_VALUE, CONFLICT);
            store.insertRevision(card, current + 1, content);
            store.advanceCard(card, current + 1);
            return new Receipt(command, null, null, card, current + 1);
        }, expected, content.front(), content.back(), content.hint());
    }

    @Override
    public Receipt attach(UUID command, UUID deckId, long expected, UUID card) {
        return mutate("attach_card", command, deckId, card, owner -> {
            Deck deck = editable(owner, deckId, expected);
            require(store.position(deckId, card).isEmpty(), CONFLICT);
            store.add(owner, deckId, card, nextPosition(deckId));
            return updateOrder(command, deck, card, null);
        }, expected);
    }

    @Override
    public Receipt detach(UUID command, UUID deckId, long expected, UUID card) {
        return mutate("detach_card", command, deckId, card, owner -> {
            Deck deck = editable(owner, deckId, expected);
            store.remove(deckId, card, present(store.position(deckId, card)));
            return updateOrder(command, deck, card, null);
        }, expected);
    }

    @Override
    public Receipt move(UUID command, UUID deckId, long expected, UUID card, int position) {
        require(position > 0, INVALID);
        return mutate("move_card", command, deckId, card, owner -> {
            Deck deck = editable(owner, deckId, expected);
            int previous = present(store.position(deckId, card));
            require(position <= store.lastPosition(deckId), INVALID);
            store.move(deckId, card, previous, position);
            return updateOrder(command, deck, card, null);
        }, expected, position);
    }

    private Receipt mutate(String operation, UUID command, UUID deck, UUID card, Function<UUID, Receipt> change,
                           Object... input) {
        require(command != null, INVALID);
        byte[] fingerprint = fingerprint(operation, deck, card, input);
        return run(operation, owner -> {
            if (deck != null) present(store.deck(owner, deck, Lock.NONE));
            if (card != null) present(store.cardVersion(owner, card, false));
            var saved = store.lockCommand(owner, command, operation, fingerprint);
            require(MessageDigest.isEqual(fingerprint, saved.fingerprint()), CONFLICT);
            if (saved.receipt().deckId() != null || saved.receipt().cardId() != null) return saved.receipt();
            Receipt receipt = change.apply(owner);
            store.complete(owner, receipt);
            return receipt;
        });
    }

    private byte[] fingerprint(String operation, UUID deck, UUID card, Object[] input) {
        try {
            // Versioned fixed field order; replay evidence persists no title or card text.
            return MessageDigest.getInstance("SHA-256").digest(
                    json.writeValueAsBytes(Arrays.asList("flashcard/v1", operation, deck, card, input)));
        } catch (JsonProcessingException | NoSuchAlgorithmException failure) {
            throw new Failure(UNAVAILABLE);
        }
    }

    private Deck editable(UUID owner, UUID id, long expected) {
        Deck deck = present(store.deck(owner, id, Lock.WRITE));
        require(!deck.archived() && deck.version() == expected && deck.version() < Long.MAX_VALUE, CONFLICT);
        return deck;
    }

    private int nextPosition(UUID deck) {
        int last = store.lastPosition(deck);
        require(last < Integer.MAX_VALUE, CONFLICT);
        return last + 1;
    }

    private Receipt updateOrder(UUID command, Deck deck, UUID card, Long cardVersion) {
        store.updateDeck(deck.deckId(), deck.title(), deck.version() + 1, false);
        return deckReceipt(command, deck, card, cardVersion);
    }

    private static Receipt deckReceipt(UUID command, Deck deck, UUID card, Long version) {
        return new Receipt(command, deck.deckId(), deck.version() + 1, card, version);
    }

    private <T> T run(String operation, Function<UUID, T> action) {
        boolean joined = TransactionSynchronizationManager.isActualTransactionActive();
        require(!joined || !TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                && Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                    .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()), UNAVAILABLE);
        var sample = Timer.start(metrics);
        String outcome = "unavailable";
        try {
            T result = transaction.execute(status -> {
                try {
                    var authentication = SecurityContextHolder.getContext().getAuthentication();
                    require(authentication != null && authentication.isAuthenticated()
                            && authentication.getPrincipal() instanceof UserDetails, MISSING);
                    UUID owner = present(users.lockActiveUserId(authentication.getName()));
                    return action.apply(owner);
                } catch (DataAccessException failure) {
                    throw new Failure(UNAVAILABLE);
                }
            });
            if (joined) {
                if (TransactionSynchronizationManager.isSynchronizationActive()) {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            observe(sample, operation, switch (status) {
                                case STATUS_COMMITTED -> "success";
                                case STATUS_ROLLED_BACK -> "rolled_back";
                                default -> "unavailable";
                            });
                        }
                    });
                    outcome = null;
                }
            } else {
                outcome = "success";
            }
            return result;
        } catch (DataAccessException | TransactionException failure) {
            throw new Failure(UNAVAILABLE);
        } catch (Failure failure) {
            outcome = failure.reason().name().toLowerCase(java.util.Locale.ROOT);
            throw failure;
        } finally {
            if (outcome != null) observe(sample, operation, outcome);
        }
    }

    private void observe(Timer.Sample sample, String operation, String outcome) {
        try {
            sample.stop(metrics.timer("quizmaker.flashcards.operation", "operation", operation, "outcome", outcome));
        } catch (RuntimeException ignored) {
            // Optional telemetry cannot change the command's outcome.
        }
    }

    private static int pageFetch(int limit) {
        require(limit > 0 && limit <= PAGE_MAX, INVALID);
        return limit + 1;
    }

    private static <T> Page<T> page(List<T> rows, int limit) {
        return new Page<>(List.copyOf(rows.subList(0, Math.min(rows.size(), limit))), rows.size() > limit);
    }

    private record Page<T>(List<T> rows, boolean more) {
        <K> K next(Function<T, K> key) { return more ? key.apply(rows.get(rows.size() - 1)) : null; }
    }

    private static <T> T present(Optional<T> value) {
        return value.orElseThrow(() -> new Failure(MISSING));
    }

    private static void validate(Text content) {
        require(content != null, INVALID);
        text(content.front(), SIDE_MAX, true);
        text(content.back(), SIDE_MAX, true);
        text(content.hint(), HINT_MAX, false);
    }

    private static void text(String value, int maximum, boolean required) {
        if (value == null) {
            require(!required, INVALID);
            return;
        }
        require(!value.isBlank() && value.codePointCount(0, value.length()) <= maximum
                && value.codePoints().noneMatch(point -> point == 0 || point >= 0xD800 && point <= 0xDFFF), INVALID);
    }

    private static void require(boolean condition, Failure.Reason reason) {
        if (!condition) throw new Failure(reason);
    }
}
