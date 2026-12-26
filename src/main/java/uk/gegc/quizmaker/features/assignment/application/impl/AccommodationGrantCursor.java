package uk.gegc.quizmaker.features.assignment.application.impl;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Head;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;

import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.INVALID_INPUT;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

/** A position in the live grant list. Changing the publication, actor, scope or filter invalidates it. */
final class AccommodationGrantCursor {
    private static final String MAC = "HmacSHA256";
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private final SecretKeySpec key;

    AccommodationGrantCursor(AuthRateLimitProperties properties) {
        var root = new SecretKeySpec(properties.getKeySecret().getBytes(StandardCharsets.UTF_8), MAC);
        key = new SecretKeySpec(sign(root, "quizmaker:accommodation-grant-cursor:v1"), MAC);
    }

    String encode(Head head, UUID actor, UUID learner, UUID after) {
        var context = head.assignmentId() + ":" + head.scope().organizationId() + ":" + head.publicationId()
                + ":" + actor + ":" + learner + ":" + after;
        return ENCODER.encodeToString(ByteBuffer.allocate(48)
                .putLong(after.getMostSignificantBits()).putLong(after.getLeastSignificantBits())
                .put(sign(key, context)).array());
    }

    UUID decode(Head head, UUID actor, UUID learner, String cursor) {
        if (cursor == null) return null;
        require(cursor.length() == 64, INVALID_INPUT);
        try {
            var data = ByteBuffer.wrap(Base64.getUrlDecoder().decode(cursor));
            require(data.remaining() == 48, INVALID_INPUT);
            var after = new UUID(data.getLong(), data.getLong());
            var expected = encode(head, actor, learner, after);
            require(MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                    cursor.getBytes(StandardCharsets.US_ASCII)), INVALID_INPUT);
            return after;
        } catch (IllegalArgumentException invalid) {
            throw new AssignmentPublicationException(INVALID_INPUT);
        }
    }

    private static byte[] sign(SecretKeySpec key, String value) {
        try {
            var mac = Mac.getInstance(MAC);
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Grant cursor unavailable");
        }
    }
}
