package uk.gegc.quizmaker.features.attempt.application.offline;

import java.util.Optional;
import javax.crypto.SecretKey;

/** Installation-owned key source. A retired or unavailable version cannot be substituted. */
public interface OfflinePackageKeys {
    record Active(int version, SecretKey key) {
        @Override public String toString() { return "OfflinePackageActiveKey[redacted]"; }
    }

    Optional<Active> active();
    Optional<SecretKey> readable(int version);
}
