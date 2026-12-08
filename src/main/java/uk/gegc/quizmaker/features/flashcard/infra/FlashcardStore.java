package uk.gegc.quizmaker.features.flashcard.infra;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gegc.quizmaker.features.flashcard.domain.Flashcards.*;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class FlashcardStore {
    private static final String CARD_COLUMNS = "BIN_TO_UUID(c.card_id) card_id, r.version, r.front, r.back, r.hint";
    private static final String DECK_COLUMNS = "BIN_TO_UUID(d.deck_id) deck_id, d.title, d.version, d.archived";
    private static final UUID FIRST = new UUID(0, 0);

    private final JdbcTemplate jdbc;

    public FlashcardStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Deck> deck(UUID owner, UUID id, Lock lock) {
        return query("SELECT " + DECK_COLUMNS + """
                 FROM flashcard_deck d WHERE d.owner_id=UUID_TO_BIN(?) AND d.deck_id=UUID_TO_BIN(?)
                """ + lock.sql, FlashcardStore::deck, owner, id).stream().findFirst();
    }

    public List<Deck> decks(UUID owner, boolean archived, UUID after, int limit) {
        return query("SELECT " + DECK_COLUMNS + """
                 FROM flashcard_deck d WHERE d.owner_id=UUID_TO_BIN(?) AND d.archived=?
                 AND d.deck_id>UUID_TO_BIN(?) ORDER BY d.deck_id LIMIT ?
                """, FlashcardStore::deck, owner, archived, after == null ? FIRST : after, limit);
    }

    public Optional<Long> cardVersion(UUID owner, UUID id, boolean lock) {
        return query("""
                SELECT version FROM flashcard WHERE owner_id=UUID_TO_BIN(?) AND card_id=UUID_TO_BIN(?)
                """ + (lock ? " FOR UPDATE" : ""), (rs, row) -> rs.getLong(1), owner, id).stream().findFirst();
    }

    public Optional<Card> card(UUID owner, UUID id, Long version) {
        return query("SELECT " + CARD_COLUMNS + """
                 FROM flashcard c JOIN flashcard_revision r
                   ON r.card_id=c.card_id AND r.version=COALESCE(?,c.version)
                 WHERE c.owner_id=UUID_TO_BIN(?) AND c.card_id=UUID_TO_BIN(?)
                """, FlashcardStore::card, version, owner, id).stream().findFirst();
    }

    public List<Card> cards(UUID owner, UUID after, int limit) {
        return query("SELECT " + CARD_COLUMNS + """
                 FROM flashcard c JOIN flashcard_revision r ON r.card_id=c.card_id AND r.version=c.version
                 WHERE c.owner_id=UUID_TO_BIN(?) AND c.card_id>UUID_TO_BIN(?) ORDER BY c.card_id LIMIT ?
                """, FlashcardStore::card, owner, after == null ? FIRST : after, limit);
    }

    public List<Entry> entries(UUID deck, int after, int limit) {
        return query("SELECT a.position, " + CARD_COLUMNS + """
                 FROM flashcard_attachment a JOIN flashcard c ON c.card_id=a.card_id
                 JOIN flashcard_revision r ON r.card_id=c.card_id AND r.version=c.version
                 WHERE a.deck_id=UUID_TO_BIN(?) AND a.position>? ORDER BY a.position LIMIT ?
                """, (rs, row) -> new Entry(rs.getInt("position"), card(rs, row)), deck, after, limit);
    }

    public void insertDeck(UUID owner, UUID id, String title) {
        update("INSERT INTO flashcard_deck (deck_id,owner_id,title,version) VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),?,1)",
                id, owner, title);
    }

    public void updateDeck(UUID id, String title, long version, boolean archived) {
        update("UPDATE flashcard_deck SET title=?,version=?,archived=? WHERE deck_id=UUID_TO_BIN(?)",
                title, version, archived, id);
    }

    public void insertCard(UUID owner, UUID id) {
        update("INSERT INTO flashcard (card_id,owner_id,version) VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),1)", id, owner);
    }

    public void insertRevision(UUID card, long version, Text text) {
        update("INSERT INTO flashcard_revision (card_id,version,front,back,hint) VALUES (UUID_TO_BIN(?),?,?,?,?)",
                card, version, text.front(), text.back(), text.hint());
    }

    public void advanceCard(UUID card, long version) {
        update("UPDATE flashcard SET version=? WHERE card_id=UUID_TO_BIN(?)", version, card);
    }

    public Optional<Integer> position(UUID deck, UUID card) {
        return query("SELECT position FROM flashcard_attachment WHERE deck_id=UUID_TO_BIN(?) AND card_id=UUID_TO_BIN(?)",
                (rs, row) -> rs.getInt(1), deck, card).stream().findFirst();
    }

    public int lastPosition(UUID deck) {
        return query("SELECT COALESCE(MAX(position),0) FROM flashcard_attachment WHERE deck_id=UUID_TO_BIN(?)",
                (rs, row) -> rs.getInt(1), deck).get(0);
    }

    public void add(UUID owner, UUID deck, UUID card, int position) {
        update("""
                INSERT INTO flashcard_attachment (owner_id,deck_id,card_id,position)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),UUID_TO_BIN(?),?)
                """, owner, deck, card, position);
    }

    public void remove(UUID deck, UUID card, int position) {
        update("DELETE FROM flashcard_attachment WHERE deck_id=UUID_TO_BIN(?) AND card_id=UUID_TO_BIN(?)", deck, card);
        shiftDown(deck, position, Integer.MAX_VALUE);
    }

    public void move(UUID deck, UUID card, int from, int to) {
        if (from == to) return;
        // Position zero is vacant under the exclusive deck lock. Order the shift to avoid unique-key collisions.
        setPosition(deck, card, 0);
        if (from < to) {
            shiftDown(deck, from, to);
        } else {
            update("""
                    UPDATE flashcard_attachment SET position=position+1
                    WHERE deck_id=UUID_TO_BIN(?) AND position>=? AND position<? ORDER BY position DESC
                    """, deck, to, from);
        }
        setPosition(deck, card, to);
    }

    private void setPosition(UUID deck, UUID card, int position) {
        update("UPDATE flashcard_attachment SET position=? WHERE deck_id=UUID_TO_BIN(?) AND card_id=UUID_TO_BIN(?)",
                position, deck, card);
    }

    private void shiftDown(UUID deck, int exclusiveStart, int end) {
        update("""
                UPDATE flashcard_attachment SET position=position-1
                WHERE deck_id=UUID_TO_BIN(?) AND position>? AND position<=? ORDER BY position
                """, deck, exclusiveStart, end);
    }

    public SavedCommand lockCommand(UUID owner, UUID command, String operation, byte[] fingerprint) {
        update("""
                INSERT INTO flashcard_command (owner_id,command_id,operation,fingerprint)
                VALUES (UUID_TO_BIN(?),UUID_TO_BIN(?),?,?)
                ON DUPLICATE KEY UPDATE command_id=flashcard_command.command_id
                """, owner, command, operation, fingerprint);
        return query("""
                SELECT fingerprint,BIN_TO_UUID(deck_id) deck_id,deck_version,BIN_TO_UUID(card_id) card_id,card_version
                FROM flashcard_command WHERE owner_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?) FOR UPDATE
                """, (rs, row) -> new SavedCommand(rs.getBytes("fingerprint"),
                new Receipt(command, uuid(rs, "deck_id"), rs.getObject("deck_version", Long.class),
                        uuid(rs, "card_id"), rs.getObject("card_version", Long.class))), owner, command).get(0);
    }

    public void complete(UUID owner, Receipt receipt) {
        update("""
                UPDATE flashcard_command SET deck_id=UUID_TO_BIN(?), deck_version=?, card_id=UUID_TO_BIN(?), card_version=?
                WHERE owner_id=UUID_TO_BIN(?) AND command_id=UUID_TO_BIN(?)
                """, receipt.deckId(), receipt.deckVersion(), receipt.cardId(), receipt.cardVersion(), owner, receipt.commandId());
    }

    private static Deck deck(ResultSet rs, int row) throws SQLException {
        return new Deck(uuid(rs, "deck_id"), rs.getString("title"), rs.getLong("version"), rs.getBoolean("archived"));
    }

    private static Card card(ResultSet rs, int row) throws SQLException {
        return new Card(uuid(rs, "card_id"), rs.getLong("version"), rs.getString("front"), rs.getString("back"), rs.getString("hint"));
    }

    private static UUID uuid(ResultSet rs, String name) throws SQLException {
        String value = rs.getString(name);
        return value == null ? null : UUID.fromString(value);
    }

    // Bind via the driver so Spring JDBC TRACE cannot log private query and mutation arguments.
    private static void bind(PreparedStatement statement, Object[] values) throws SQLException {
        for (int index = 0; index < values.length; index++) {
            Object value = values[index];
            statement.setObject(index + 1, value instanceof UUID ? value.toString() : value);
        }
    }

    private <T> List<T> query(String sql, RowMapper<T> mapper, Object... values) {
        return jdbc.query(sql, statement -> bind(statement, values), mapper);
    }

    private void update(String sql, Object... values) {
        jdbc.update(sql, statement -> bind(statement, values));
    }

    public enum Lock {
        NONE(""), READ(" FOR SHARE"), WRITE(" FOR UPDATE");

        private final String sql;

        Lock(String sql) { this.sql = sql; }
    }

    public record SavedCommand(byte[] fingerprint, Receipt receipt) {}
}
