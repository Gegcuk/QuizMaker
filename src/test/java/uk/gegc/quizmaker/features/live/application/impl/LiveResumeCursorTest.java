package uk.gegc.quizmaker.features.live.application.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.auth.config.AuthRateLimitProperties;
import uk.gegc.quizmaker.features.live.application.impl.LiveResumeCursor.Role;
import uk.gegc.quizmaker.features.live.application.impl.LiveResumeCursor.Scope;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class LiveResumeCursorTest {
    private final AuthRateLimitProperties auth = new AuthRateLimitProperties();
    private final Scope scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), Role.PARTICIPANT);
    private final Instant now = Instant.parse("2026-12-07T20:00:00.123Z");

    @BeforeEach void configureSigning() {
        auth.setKeySecret("synthetic-live-cursor-test-key");
    }

    @Test void aCursorSurvivesRestartAndExpiresAtExactlyFifteenMinutes() {
        var cursor = new LiveResumeCursor(auth).issue(scope, 42, now);
        var restarted = new LiveResumeCursor(auth);

        assertThat(cursor.token()).matches("[A-Za-z0-9_-]{66}");
        assertThat(cursor.expiresAt()).isEqualTo(now.plusSeconds(900));
        assertThat(restarted.position(scope, cursor.token(), cursor.expiresAt().minusNanos(1))).hasValue(42);
        assertThat(restarted.position(scope, cursor.token(), cursor.expiresAt())).isEmpty();
        assertThat(restarted.position(scope, cursor.token(), cursor.expiresAt().plusMillis(1))).isEmpty();
    }

    @Test void aCursorIsBoundToTheSessionSubjectRoleAndFormat() {
        var codec = new LiveResumeCursor(auth);
        var token = codec.issue(scope, 42, now).token();
        String changedSignature = token.substring(0, 40) + (token.charAt(40) == 'A' ? 'B' : 'A') + token.substring(41);
        String changedFormat = "A" + (token.charAt(1) == 'g' ? "w" : "g") + token.substring(2);

        assertThat(codec.position(new Scope(UUID.randomUUID(), scope.subject(), scope.role()), token, now)).isEmpty();
        assertThat(codec.position(new Scope(scope.session(), UUID.randomUUID(), scope.role()), token, now)).isEmpty();
        assertThat(codec.position(new Scope(scope.session(), scope.subject(), Role.HOST), token, now)).isEmpty();
        assertThat(codec.position(scope, changedSignature, now)).isEmpty();
        assertThat(codec.position(scope, changedFormat, now)).isEmpty();
        assertThat(codec.position(scope, "!".repeat(66), now)).isEmpty();
        assertThat(codec.position(scope, token + "=", now)).isEmpty();
    }
}
