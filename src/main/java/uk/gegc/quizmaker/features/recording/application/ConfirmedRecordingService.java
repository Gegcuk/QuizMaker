package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Conversion;

import java.util.UUID;

/** Internal worker only. Conversion evidence alone never publishes a transcript or settles a reservation. */
public interface ConfirmedRecordingService {
    /** Call outside a transaction with a committed workflow claim. Admission failures use RecordingAdmissionService.Rejected. */
    Conversion convert(Claim claim);

    /** An opaque lookup key, never proof of authorization or a client command. */
    record Claim(UUID stageId, UUID claimId) {
        @Override public String toString() { return "RecordingClaim[redacted]"; }
    }
}
