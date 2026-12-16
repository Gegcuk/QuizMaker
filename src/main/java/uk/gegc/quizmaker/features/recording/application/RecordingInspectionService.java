package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery.Track;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Receipt;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Authenticated owner operations. A version identifies a single select or retry command on this revision. */
public interface RecordingInspectionService {
    Progress read(UUID recordingId);
    Progress select(UUID recordingId, UUID revision, long version, int stream);
    Progress retry(UUID recordingId, UUID revision, long version);

    /** The quote writer must already own a transaction and bind its offer to this version through commit. */
    Evidence forQuote(UUID recordingId, UUID revision, long version);

    enum State { INSPECTING, TRACK_SELECTION_REQUIRED, READY, PROCESSING_UNAVAILABLE, INVALID_SOURCE, EXPIRED, CLOSED }

    record Media(Format format, String mime) {
        @Override public String toString() { return "RecordingMedia[redacted]"; }
    }

    record Progress(Receipt receipt, long version, State state, List<Track> choices, Integer selectedStream) {
        public Progress { choices = List.copyOf(choices); }
        /** #296 handoff. READY needs a separate committed offer from the workflow before HTTP projection. */
        public Optional<RecordingStateReader.Snapshot> beforeOffer() {
            RecordingStateReader.Stage stage = switch (state) {
                case INSPECTING -> RecordingStateReader.Step.INSPECTING;
                case INVALID_SOURCE -> RecordingStateReader.Step.INVALID_SOURCE;
                case PROCESSING_UNAVAILABLE -> RecordingStateReader.Step.PROCESSING_UNAVAILABLE;
                case EXPIRED -> RecordingStateReader.Step.EXPIRED;
                case TRACK_SELECTION_REQUIRED -> new RecordingStateReader.Selection(choices.stream()
                        .map(t -> new RecordingStateReader.Track(t.stream(), t.language())).toList(), choices.size() == 1);
                case READY, CLOSED -> null;
            };
            if (stage == null) return Optional.empty();
            var source = receipt.source();
            return Optional.of(new RecordingStateReader.Snapshot(1, source.scope(), source, source.revisionId(), version, stage));
        }

        @Override public String toString() { return "RecordingProgress[redacted]"; }
    }

    record Evidence(long version, Media media, TranscriptionQuote.Source source) {
        @Override public String toString() { return "InspectedSource[redacted]"; }
    }
}
