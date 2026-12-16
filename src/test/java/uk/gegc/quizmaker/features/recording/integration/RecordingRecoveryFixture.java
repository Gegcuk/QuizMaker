package uk.gegc.quizmaker.features.recording.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.recording.application.*;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.domain.RecordingHistory;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

/** Independent test installation. Only the writer can create removal facts. */
final class RecordingRecoveryFixture implements RecordingRestoreContext, RecordingRemovalJournal, RecordingRetentionAuthority {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final UUID actor = UUID.randomUUID();
    Path root;
    Key grantedKey;
    List<Window> otherScopes = List.of();
    boolean authorized = true;
    boolean unavailable;
    int policy = 1;
    long version = 7;
    final Map<UUID, Protection> protections = new ConcurrentHashMap<>();
    Runnable afterBegin = () -> {};

    void reset(Path directory) {
        root = directory;
        grantedKey = null;
        otherScopes = List.of();
        authorized = true;
        unavailable = false;
        policy = 1;
        version = 7;
        protections.clear();
        afterBegin = () -> {};
    }

    @Override public List<Window> lockWindows(UUID owner) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
        Path manifest = root.resolve(owner + ".window");
        if (!Files.exists(manifest)) return List.of();
        var result = new java.util.ArrayList<>(otherScopes);
        result.add(load(manifest, Window.class));
        return result;
    }

    @Override public boolean lockInventory(Action action) {
        return authorized;
    }

    @Override public boolean lockReplay(Window window) {
        return authorized;
    }

    @Override public Grant lock(Key key, Action action) {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
        if (!authorized) return null;
        return new Grant(grantedKey == null ? key : grantedKey, actor, policy, version, protections.getOrDefault(key.revision(), Protection.CLEAR),
                Instant.parse("2100-01-01T00:00:00Z"));
    }

    @Override public void begin(Intent intent) {
        outside();
        writeOnce(file(intent, ".intent"), intent);
        afterBegin.run();
    }

    @Override public void complete(Removal removal) {
        outside();
        assertThat(load(file(removal.intent(), ".intent"), Intent.class)).isEqualTo(removal.intent());
        writeOnce(file(removal.intent(), ".done"), removal);
    }

    @Override public Entry read(Window window, long position) {
        outside();
        if (unavailable) throw new IllegalStateException("private-history");
        return load(root.resolve("entry-" + position), Entry.class);
    }

    record Saved(Fact source, Long inspection, Copy copy, boolean absent) {
        Saved(Fact source, Long inspection, Copy copy) { this(source, inspection, copy, false); }
    }

    Window certify(UUID owner, RecordingStateReader.Scope scope, List<Saved> originals) {
        String next = RecordingHistory.END;
        Window manifest = new Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), owner,
                scope, 0, originals.size(), next);
        for (int i = originals.size(); i > 0; --i) {
            var saved = originals.get(i - 1);
            Removal removal = load(root.resolve(saved.source().source().revisionId() + ".done"), Removal.class);
            Entry entry = new Entry(removal, saved.absent() ? null : saved.source(), saved.inspection(), saved.copy(), next);
            write(root.resolve("entry-" + i), entry);
            next = RecordingHistory.link(manifest, i, entry);
        }
        Window certified = new Window(manifest.restoreId(), manifest.snapshot(), manifest.lineage(), owner, scope,
                manifest.after(), manifest.through(), next);
        write(root.resolve(owner + ".window"), certified);
        return certified;
    }

    private Path file(Intent intent, String suffix) {
        return root.resolve(intent.terminal().source().revisionId() + suffix);
    }

    private void outside() {
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
    }

    private void writeOnce(Path path, Object value) {
        if (!Files.exists(path)) write(path, value);
        assertThat(load(path, value.getClass())).isEqualTo(value);
    }

    void write(Path path, Object value) {
        try { json.writeValue(path.toFile(), value); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private <T> T load(Path path, Class<T> type) {
        try { return json.readValue(path.toFile(), type); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
