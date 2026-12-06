package uk.gegc.quizmaker.features.attempt.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Header;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageStore.Stored;

/** Internal participant operations. An issue call represents an explicit offline opt-in. */
public interface OfflinePackageService {
    record Command(UUID attemptId, UUID formId, long expectedStateVersion, UUID commandId) {
        @Override public String toString() { return "OfflinePackageCommand[redacted]"; }
    }

    record Package(Header header, byte[] protectedBytes) {
        public Package { protectedBytes = protectedBytes.clone(); }
        @Override public byte[] protectedBytes() { return protectedBytes.clone(); }
        public int protectedSize() { return protectedBytes.length; }
        @Override public String toString() { return "OfflinePackage[redacted]"; }
    }

    Package issue(Command command, Limits limits);

    /** Reauthorizes the participant and authenticates both the stored bytes and their binding. */
    Package verify(UUID attemptId, UUID packageId, Limits limits);

    /** Internal replay boundary. Must be used in the transaction that owns the command. */
    DraftReplayScope authorizeDraftReplay(UUID attemptId, UUID packageId, Limits limits, DraftReplayProof previous);

    /** Locks current replay authority, including for read-only receipt recovery after submission. */
    FinalReplayScope authorizeFinalReplay(UUID attemptId, UUID packageId, Limits limits, Stored previous);

    record DraftReplayProof(Stored binding, boolean draftsAllowed) { }

    record DraftReplayScope(DraftReplayProof proof, AttemptAccessService.Access access) { }

    record FinalReplayScope(Stored binding, AttemptAccessService.Access access) { }

    /** Idempotently invalidates the exact package and discards its stored payload. */
    void revoke(UUID attemptId, UUID packageId);
}
