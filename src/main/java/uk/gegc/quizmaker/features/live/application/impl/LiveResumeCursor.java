package uk.gegc.quizmaker.features.live.application.impl;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.live.application.LiveResumeService;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.OptionalLong;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = LiveResumeService.HTTP_ENABLED, havingValue = "true")
public final class LiveResumeCursor {
    private static final String MAC = "HmacSHA256";
    private static final byte FORMAT = 1;
    private static final int PAYLOAD_BYTES = 1 + 2 * Long.BYTES;
    private static final int TOKEN_BYTES = PAYLOAD_BYTES + 32;
    private static final int TOKEN_LENGTH = 66;
    private static final Duration LIFETIME = Duration.ofMinutes(15);
    private static final Base64.Encoder ENCODE = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODE = Base64.getUrlDecoder();

    private final SecretKeySpec key;

    LiveResumeCursor(AuthRateLimitProperties auth) {
        var root = new SecretKeySpec(auth.getKeySecret().getBytes(StandardCharsets.UTF_8), MAC);
        var context = "quizmaker:live:resume-cursor:v1".getBytes(StandardCharsets.UTF_8);
        key = new SecretKeySpec(sign(root, context), MAC);
    }

    LiveResumeService.Cursor issue(Scope scope, long sequence, Instant now) {
        long expiry = now.plus(LIFETIME).toEpochMilli();
        byte[] payload = ByteBuffer.allocate(PAYLOAD_BYTES).put(FORMAT).putLong(sequence).putLong(expiry).array();
        var token = ByteBuffer.allocate(TOKEN_BYTES).put(payload).put(sign(key, scope.bytes(), payload));
        return new LiveResumeService.Cursor(ENCODE.encodeToString(token.array()), Instant.ofEpochMilli(expiry));
    }

    OptionalLong position(Scope scope, String token, Instant now) {
        if (token == null || token.length() != TOKEN_LENGTH) return OptionalLong.empty();
        byte[] bytes;
        try {
            bytes = DECODE.decode(token);
        } catch (IllegalArgumentException invalid) {
            return OptionalLong.empty();
        }
        if (bytes.length != TOKEN_BYTES || !ENCODE.encodeToString(bytes).equals(token) || bytes[0] != FORMAT) {
            return OptionalLong.empty();
        }
        var payload = Arrays.copyOf(bytes, PAYLOAD_BYTES);
        var signature = Arrays.copyOfRange(bytes, PAYLOAD_BYTES, TOKEN_BYTES);
        if (!MessageDigest.isEqual(signature, sign(key, scope.bytes(), payload))) return OptionalLong.empty();

        var data = ByteBuffer.wrap(payload).position(1);
        long position = data.getLong();
        long expiry = data.getLong();
        return position >= 0 && now.toEpochMilli() < expiry ? OptionalLong.of(position) : OptionalLong.empty();
    }

    private static byte[] sign(SecretKeySpec key, byte[] scope, byte... payload) {
        try {
            Mac mac = Mac.getInstance(MAC);
            mac.init(key);
            mac.update(scope);
            return mac.doFinal(payload);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Live cursor signing is unavailable");
        }
    }

    enum Role {
        PARTICIPANT((byte) 1), HOST((byte) 2);

        private final byte wireId;

        Role(byte wireId) { this.wireId = wireId; }
    }

    /** Identifiers are authenticated as context and never appear in the token. */
    record Scope(UUID session, UUID subject, Role role) {
        byte[] bytes() {
            return ByteBuffer.allocate(1 + 4 * Long.BYTES).put(role.wireId)
                    .putLong(session.getMostSignificantBits()).putLong(session.getLeastSignificantBits())
                    .putLong(subject.getMostSignificantBits()).putLong(subject.getLeastSignificantBits()).array();
        }
    }
}
