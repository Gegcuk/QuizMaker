package uk.gegc.quizmaker.features.attempt.application.impl;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;

/** An independently accounted, durable request quota for an offline replay operation. */
final class OfflineReplayQuota {
    private static final String ALGORITHM = "HmacSHA256";
    private final AuthRateLimitStore store;
    private final String dimension;
    private final int limit;
    private final Duration window;
    private final SecretKeySpec key;

    OfflineReplayQuota(AuthRateLimitStore store, AuthRateLimitProperties auth, String dimension, int limit, int seconds) {
        this.store = store;
        this.dimension = dimension;
        this.limit = limit;
        this.window = Duration.ofSeconds(seconds);
        var installationKey = new SecretKeySpec(auth.getKeySecret().getBytes(StandardCharsets.UTF_8), ALGORITHM);
        this.key = new SecretKeySpec(hmac(installationKey, "quizmaker:" + dimension + ":v1"), ALGORITHM);
    }

    long admit(UUID subject) {
        var digest = HexFormat.of().formatHex(hmac(key, subject.toString()));
        return store.admit(List.of(new AuthRateLimitStore.Quota(digest, dimension, limit, window, true)), true);
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            var mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Offline replay limiter digest unavailable");
        }
    }
}
