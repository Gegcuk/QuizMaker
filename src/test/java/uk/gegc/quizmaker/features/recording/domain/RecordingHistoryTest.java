package uk.gegc.quizmaker.features.recording.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Intent;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Submission;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Source;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.INVALID_EVIDENCE;
import static uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome.*;

class RecordingHistoryTest {
    private final Submission submission = new Submission(UUID.randomUUID(), 100, "ab".repeat(32), null);
    private final Source source = new Source(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            new Scope(UUID.randomUUID(), null), Instant.parse("2026-12-14T14:00:00.123456789Z"));
    private final Instant expiry = source.uploadedAt().plusSeconds(86400);

    @ParameterizedTest @EnumSource(value = Outcome.class, names = {"PENDING", "FAILED"})
    void expiryAppliesToHistoricalEvidenceAtNanosecondPrecision(Outcome outcome) {
        var fact = new Fact(1, source, 3, outcome, false, null);
        reject(new Intent(fact, 1, 0, expiry.minusNanos(1), submission));
        var exact = new Intent(fact, 1, 0, expiry, submission);
        assertThat(RecordingHistory.validate(exact)).isEqualTo(exact);
    }

    @Test void unknownVersionsUnresolvedWorkAndInvalidDeliveryCannotAuthorizeRemoval() {
        reject(new Intent(new Fact(2, source, 1, CANCELLED, false, null), 1, 0, expiry, submission));
        reject(new Intent(new Fact(1, source, 1, INVALID, false, null), 2, 0, expiry, submission));
        reject(new Intent(new Fact(1, source, 1, CANCELLED, true, null), 1, 0, expiry, submission));
        reject(new Intent(new Fact(1, source, 1, UNKNOWN, false, null), 1, 0, expiry, submission));
        reject(new Intent(new Fact(1, source, 1, RUNNING, false, null), 1, 0, expiry, submission));
        reject(new Intent(new Fact(1, source, 1, DELIVERED, false, null), 1, 0, expiry, submission));
        reject(new Intent(new Fact(1, source, 1, INVALID, false, UUID.randomUUID()), 1, 0, expiry, submission));
    }

    private void reject(Intent intent) {
        assertThatThrownBy(() -> RecordingHistory.validate(intent))
                .isInstanceOfSatisfying(Rejected.class, e -> assertThat(e.reason()).isEqualTo(INVALID_EVIDENCE));
    }
}
