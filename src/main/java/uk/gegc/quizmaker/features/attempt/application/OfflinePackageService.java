package uk.gegc.quizmaker.features.attempt.application;

import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Header;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;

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

    /** Idempotently invalidates the exact package and discards its stored payload. */
    void revoke(UUID attemptId, UUID packageId);
}
