package uk.gegc.quizmaker.features.recording.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Fact;
import uk.gegc.quizmaker.features.recording.application.RecordingLifecycleAuthority.Outcome;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Copy;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Entry;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Intent;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Removal;
import uk.gegc.quizmaker.features.recording.application.RecordingRemovalJournal.Submission;
import uk.gegc.quizmaker.features.recording.application.RecordingRestoreContext.Window;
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

    @ParameterizedTest @EnumSource(value = Outcome.class, names = {"CANCELLED", "INVALID", "DELIVERED"})
    void aDifferentOutcomeAfterFailureRequiresRoomForAConfirmedRetry(Outcome outcome) {
        var saved = new Fact(1, source, 3, FAILED, false, null);
        UUID transcript = outcome == DELIVERED ? UUID.randomUUID() : null;
        rejectHistory(saved, new Fact(1, source, 4, outcome, false, transcript));
        rejectHistory(new Fact(1, source, 3, FAILED, true, null),
                new Fact(1, source, 5, outcome, false, transcript));
    }

    @Test void aFailedRecordingCannotReturnToUnconfirmedOrChangeRevision() {
        var saved = new Fact(1, source, 3, FAILED, false, null);
        rejectHistory(saved, new Fact(1, source, 5, PENDING, false, null));
        var other = new Source(source.recordingId(), UUID.randomUUID(), source.ownerId(), source.scope(), source.uploadedAt());
        rejectHistory(saved, new Fact(1, other, 5, CANCELLED, false, null));
    }

    private void rejectHistory(Fact saved, Fact terminal) {
        var removal = new Removal(new Intent(terminal, 1, 0, expiry, submission), expiry);
        var entry = new Entry(removal, saved, null, Copy.INCLUDED, RecordingHistory.END);
        var manifest = new Window(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                source.ownerId(), source.scope(), 0, 1, RecordingHistory.END);
        // A matching link cannot make an impossible lifecycle valid.
        var window = new Window(manifest.restoreId(), manifest.snapshot(), manifest.lineage(), manifest.owner(),
                manifest.scope(), 0, 1, RecordingHistory.link(manifest, 1, entry));
        assertThatThrownBy(() -> RecordingHistory.verify(window, 1, window.root(), entry))
                .isInstanceOfSatisfying(Rejected.class, e -> assertThat(e.reason()).isEqualTo(INVALID_EVIDENCE));
    }

    private void reject(Intent intent) {
        assertThatThrownBy(() -> RecordingHistory.validate(intent))
                .isInstanceOfSatisfying(Rejected.class, e -> assertThat(e.reason()).isEqualTo(INVALID_EVIDENCE));
    }
}
