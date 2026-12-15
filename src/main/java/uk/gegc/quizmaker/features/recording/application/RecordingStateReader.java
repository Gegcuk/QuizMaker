package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The recording workflow supplies a single committed view of the requested revision and stage.
 * Resolve current scope, membership and visibility on the server for the supplied authenticated
 * account on every read. Empty means absent or inaccessible. Unavailable evidence must fail
 * the read. Do not call a provider, refresh an offer or mutate state to answer this query.
 */
@FunctionalInterface
public interface RecordingStateReader {
    Optional<Snapshot> read(UUID actorId, UUID recordingId);

    /** A null organization denotes personal scope within a known installation. */
    record Scope(UUID installationId, UUID organizationId) {
        public Scope { Objects.requireNonNull(installationId); }
        @Override public String toString() { return "RecordingScope[redacted]"; }
    }

    record Source(UUID recordingId, UUID revisionId, UUID ownerId, Scope scope, Instant uploadedAt) {
        public Source {
            Objects.requireNonNull(recordingId);
            Objects.requireNonNull(revisionId);
            Objects.requireNonNull(ownerId);
            Objects.requireNonNull(scope);
            Objects.requireNonNull(uploadedAt);
        }
        @Override public String toString() { return "RecordingSource[redacted]"; }
    }

    /** The stage references its own captured revision, independently of the source currently loaded. */
    record Snapshot(int schemaVersion, Scope currentScope, Source source, UUID stageRevisionId,
                    long stageVersion, Stage stage) {
        @Override public String toString() { return "RecordingSnapshot[redacted]"; }
    }

    sealed interface Stage permits Step, Selection, Offer, Published { }

    /** PUBLISHING includes provider output without committed delivery. Uncertain commits require reconciliation. */
    enum Step implements Stage {
        INSPECTING, INVALID_SOURCE, PROCESSING_UNAVAILABLE, TRANSCRIBING, PROVIDER_UNAVAILABLE,
        PUBLISHING, RECONCILIATION_PENDING, CANCELLED, DEFINITIVE_FAILURE, EXPIRED
    }

    /** Only stream indexes and optional normalized language codes, never raw container metadata. */
    record Track(int stream, String language) {
        public Track {
            if (stream < 0 || language != null && !language.matches("[a-z]{2,3}")) {
                throw new IllegalArgumentException("Invalid recording track");
            }
        }
        @Override public String toString() { return "RecordingTrack[redacted]"; }
    }

    record Selection(List<Track> tracks, boolean lastRemaining) implements Stage {
        public Selection(List<Track> tracks) { this(tracks, false); }

        public Selection {
            tracks = List.copyOf(tracks);
            if (tracks.isEmpty() || (tracks.size() == 1) != lastRemaining
                    || tracks.stream().map(Track::stream).distinct().count() != tracks.size()) {
                throw new IllegalArgumentException("Expected distinct audio choices");
            }
        }
        @Override public String toString() { return "RecordingSelection[redacted]"; }
    }

    record Offer(int selectedStream, TranscriptionQuote quote, boolean insufficientFunds) implements Stage {
        @Override public String toString() { return "RecordingOffer[redacted]"; }
    }

    /**
     * Only a durable transcript currently readable by its owner. Supply a separate generation
     * offer only while pending and permitted for this transcript in the current scope.
     */
    record Published(UUID transcriptId, GenerationOffer generation) implements Stage {
        @Override public String toString() { return "RecordingPublication[redacted]"; }
    }

    record GenerationOffer(UUID transcriptId, UUID offerId, long tokens) {
        @Override public String toString() { return "GenerationOffer[redacted]"; }
    }
}
