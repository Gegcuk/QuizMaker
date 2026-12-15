package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.ConfigurationRef;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Decision;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter.Segment;
import uk.gegc.quizmaker.features.recording.application.ConfirmedRecordingService.Claim;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Local workflow authority (#846). All reads participate in the router's short transaction.
 * No storage or provider calls. Missing, disputed or inaccessible evidence never permits work.
 */
public interface RecordingRoutingAuthority {
    /** Non-locking lookup of the persisted owner and revision to establish lock order. */
    Optional<Source> locate(Claim claim);

    /**
     * After the owner, source and inspection locks, lock the live claim, stage and its funding
     * through commit. Supply only an active, dispatchable execution and its independently
     * verified open reservation. Withhold cancelled, superseded, unresolved or replayed work.
     * firstStartedAt is shared by all workers, parts and retries.
     */
    Optional<Execution> lock(Claim claim);

    /**
     * Resolve a segment under the same locks. Return an exact retained part or a dispatch ID
     * from the original plan. The adapter must still acquire its own physical call permit.
     */
    Decision resolve(Execution execution, Segment segment);

    record Execution(Claim claim, Fact lifecycle, long inspectionVersion, Confirmation confirmation,
                     UUID reservationId, OpenReservation funding, ConfigurationRef configuration,
                     Instant firstStartedAt) {
        public boolean fundedFor(TranscriptionQuote.Source selected) {
            return confirmation != null && confirmation.quote().source().equals(selected)
                    && funding != null && reservationId != null && reservationId.equals(funding.id())
                    && confirmation.equals(funding.confirmation());
        }

        public Execution {
            if (configuration == null || firstStartedAt == null
                    || confirmation != null && firstStartedAt.isBefore(confirmation.confirmedAt())) {
                throw new RecordingAdmissionService.Rejected(RecordingAdmissionService.Failure.INVALID_EVIDENCE);
            }
        }

        @Override public String toString() { return "RecordingExecution[redacted]"; }
    }

    /** Current funded hold for this exact confirmation. A historical reserve receipt alone is insufficient. */
    record OpenReservation(UUID id, Confirmation confirmation) {
        @Override public String toString() { return "RecordingReservation[redacted]"; }
    }
}
