package uk.gegc.quizmaker.features.live.application.impl;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.auth.application.AuthRateLimitStore;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.live.config.LiveJoinProperties;
import uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException;

import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.RATE_LIMITED;
import static uk.gegc.quizmaker.features.live.domain.model.LiveAdmissionException.Reason.UNAVAILABLE;

@Component
@ConditionalOnProperty(name = LiveJoinProperties.ENABLED, havingValue = "true")
@EnableConfigurationProperties(LiveJoinProperties.class)
public class LiveJoinQuota {
    private static final String DIMENSION = "live-join";
    private final AuthRateLimitStore store;
    private final LiveJoinProperties properties;
    private final SecretKeySpec key;

    LiveJoinQuota(AuthRateLimitStore store, LiveJoinProperties properties, AuthRateLimitProperties auth) {
        this.store = store;
        this.properties = properties;
        this.key = new SecretKeySpec(auth.getKeySecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    void admit(UUID participant) {
        long wait;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            String digest = HexFormat.of().formatHex(mac.doFinal(
                    ("quizmaker:" + DIMENSION + ":v1:" + participant).getBytes(StandardCharsets.US_ASCII)));
            wait = store.admit(List.of(new AuthRateLimitStore.Quota(digest, DIMENSION, properties.requestsPerWindow(),
                    Duration.ofSeconds(properties.windowSeconds()), true)), true);
        } catch (GeneralSecurityException | RuntimeException unavailable) {
            throw new LiveAdmissionException(UNAVAILABLE);
        }
        if (wait > 0) throw new LiveAdmissionException(RATE_LIMITED, wait);
    }
}
