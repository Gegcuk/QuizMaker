package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.UUID;

public interface RecordingAdmissionService {
    /** Borrow the original stream. A receipt acknowledges admission only, even on late replay. */
    Receipt admit(UUID commandId, InputStream input);

    /** Publish the receipt and its pending inspection atomically. Media declarations are untrusted. */
    Receipt admitForInspection(UUID commandId, InputStream input, RecordingInspectionService.Media media);

    /** Resolve the exact currently reusable revision for the authenticated owner. */
    Receipt available(UUID recordingId);

    /** Provide a borrowed stream for authorized local inspection. No database locks during I/O. */
    <T> T read(UUID recordingId, UUID revisionId, Reader<T> reader);

    @FunctionalInterface
    interface Reader<T> {
        T read(InputStream original) throws IOException;
    }

    record Receipt(Source source, Instant expiresAt, long bytes) {
        @Override public String toString() { return "RecordingReceipt[redacted]"; }
    }

    enum Failure {
        INVALID_INPUT, TOO_LARGE, DENIED, LIMIT, BUSY, CONFLICT, EXPIRED, UNAVAILABLE, INVALID_EVIDENCE, CALLER_TRANSACTION
    }

    final class Rejected extends RuntimeException {
        private final Failure reason;
        public Rejected(Failure reason) {
            super(reason.name());
            this.reason = reason;
        }
        public Failure reason() { return reason; }
    }
}
