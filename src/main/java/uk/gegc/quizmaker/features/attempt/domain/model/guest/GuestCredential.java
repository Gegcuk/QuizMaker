package uk.gegc.quizmaker.features.attempt.domain.model.guest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;

public final class GuestCredential {
    public enum Kind {
        ENTRY("ge1."), ACCESS("ga1.");

        private final String prefix;

        Kind(String prefix) {
            this.prefix = prefix;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final Kind kind;
    private final String value;

    private GuestCredential(Kind kind, String value) {
        this.kind = kind;
        this.value = value;
    }

    public static GuestCredential generate(Kind kind) {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return new GuestCredential(kind, kind.prefix + ENCODER.encodeToString(bytes));
    }

    /** Encodes 256 bits of server-generated access material. */
    public static GuestCredential fromAccessBytes(byte[] bytes) {
        require(bytes != null && bytes.length == 32, DENIED);
        return new GuestCredential(Kind.ACCESS, Kind.ACCESS.prefix + ENCODER.encodeToString(bytes));
    }

    public static GuestCredential parse(Kind kind, String value) {
        require(kind != null && value != null && value.length() == 47 && value.startsWith(kind.prefix), DENIED);
        try {
            var encoded = value.substring(kind.prefix.length());
            require(ENCODER.encodeToString(Base64.getUrlDecoder().decode(encoded)).equals(encoded), DENIED);
            return new GuestCredential(kind, value);
        } catch (IllegalArgumentException failure) {
            throw new GuestAccessException(DENIED);
        }
    }

    public String valueForTransport() {
        return value;
    }

    public Fingerprint fingerprint(Kind expected) {
        require(kind == expected, DENIED);
        try {
            return new Fingerprint(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII))));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    @Override public String toString() {
        return "GuestCredential[redacted]";
    }

    public record Fingerprint(String hex) {
        public Fingerprint {
            require(hex != null && hex.matches("[0-9a-f]{64}"), DENIED);
        }

        public boolean matches(Fingerprint other) {
            return other != null && MessageDigest.isEqual(hex.getBytes(StandardCharsets.US_ASCII),
                    other.hex.getBytes(StandardCharsets.US_ASCII));
        }

        @Override public String toString() {
            return "GuestFingerprint[redacted]";
        }
    }
}
