package uk.gegc.quizmaker.features.recording.domain.repository;

import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Receipt;
import uk.gegc.quizmaker.features.recording.application.RecordingCleanupService.Cursor;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RecordingSourceRepository {
    void lockOwner(UUID owner);
    int occupied(UUID owner, Instant now, int limit);
    Optional<Row> command(UUID owner, UUID command);
    Optional<Row> lock(UUID owner, UUID recording);
    void claim(Key key, UUID command);
    void publish(Key key, Instant uploadedAt, long bytes, byte[] digest);
    void abort(Key key);
    void apply(Key key, Fact fact, boolean delete);
    List<Candidate> due(Cursor after, Instant now, int limit);
    void deleted(Key key);

    record Key(UUID owner, Scope scope, UUID recording, UUID revision) {
        public Source source(Instant uploadedAt) { return new Source(recording, revision, owner, scope, uploadedAt); }
        @Override public String toString() { return "RecordingKey[redacted]"; }
    }

    record Row(Key key, Receipt receipt, byte[] digest, Fact fact, boolean deleting, boolean gone, UUID command) {
        public boolean writing() { return receipt == null && !deleting && !gone; }
        @Override public String toString() { return "RecordingRow[redacted]"; }
    }

    record Candidate(Key key, Cursor cursor) { }
}
