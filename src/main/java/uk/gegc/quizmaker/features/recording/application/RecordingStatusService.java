package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus;

import java.util.UUID;

public interface RecordingStatusService {
    String ENABLED = "quizmaker.recordings.status-enabled";

    RecordingStatus read(UUID recordingId);

    enum Failure { INVALID_ID, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, UNAVAILABLE }

    final class ReadFailure extends RuntimeException {
        private final Failure reason;

        public ReadFailure(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Failure reason() { return reason; }
    }
}
