package uk.gegc.quizmaker.features.attempt.application.offline;

import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Header;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Limits;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Manifest;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflinePackageContract.Protection;
import java.util.UUID;

public interface OfflinePackageCrypto {
    /** Pins the active protection version for this issuance, including during rotation. */
    Sealer active();

    /** Returns the item count from the authenticated manifest. Never returns plaintext. */
    int authenticate(Header header, UUID commandId, byte[] protectedBytes);

    interface Sealer {
        Protection protection();
        byte[] seal(Manifest manifest, UUID commandId, Limits limits);
    }
}
