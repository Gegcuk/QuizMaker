package uk.gegc.quizmaker.features.recording.application;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus.Action;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus.State;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.*;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService.Failure;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService.ReadFailure;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingStatusServiceImpl;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RecordingStatusServiceTest {
    private static final Instant UPLOAD = Instant.parse("2026-12-14T14:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-12-15T14:00:00Z");
    private static final UUID ANNA = UUID.randomUUID();
    private static final UUID RECORDING = UUID.randomUUID();
    private static final UUID REVISION = UUID.randomUUID();
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), null);
    private static final Source SOURCE = new Source(RECORDING, REVISION, ANNA, SCOPE, UPLOAD);
    private static final Selection BILINGUAL = new Selection(List.of(new Track(0, "en"), new Track(2, "es")));
    private static final UUID TRANSCRIPT = UUID.randomUUID();
    private static final Published DELIVERED = new Published(TRANSCRIPT, null);
    private static final Published WAITING = new Published(TRANSCRIPT, new GenerationOffer(TRANSCRIPT, UUID.randomUUID(), 45));
    private static final TranscriptionQuote PRICE = price(ANNA, RECORDING, REVISION, UPLOAD);

    private static TranscriptionQuote price(UUID owner, UUID recording, UUID revision, Instant upload) {
        var source = new TranscriptionQuote.Source(owner, recording, revision, 2, new AudioDuration(1820, 1),
                upload, upload.plusSeconds(86400));
        return TranscriptionQuote.issue(source, upload.plusSeconds(900), 10);
    }

    private Snapshot snapshot(Stage stage) {
        return new Snapshot(1, SCOPE, SOURCE, REVISION, 7, stage);
    }

    private RecordingStatusService service(Snapshot snapshot, Instant now, boolean creator) {
        var access = mock(TranscriptionAccess.class);
        when(access.requireReader()).thenReturn(new TranscriptionAccess.Reader(ANNA, creator));
        RecordingStateReader reader = (actor, id) -> {
            assertThat(actor).isEqualTo(ANNA);
            assertThat(id).isEqualTo(RECORDING);
            return Optional.ofNullable(snapshot);
        };
        return new RecordingStatusServiceImpl(access, reader, Clock.fixed(now, ZoneOffset.UTC),
                mock(RecordingRecoveryService.class));
    }

    private RecordingStatus read(Stage stage, Instant now) {
        return service(snapshot(stage), now, true).read(RECORDING);
    }

    @ParameterizedTest
    @EnumSource(Step.class)
    void reconstructsTheSameCommittedStageWithoutInferringDeliveryOrConsent(Step step) {
        var now = step == Step.EXPIRED ? DEADLINE : UPLOAD.plusSeconds(3600);
        var first = read(step, now);
        assertThat(read(step, now)).isEqualTo(first);
        assertThat(first.state().name()).isEqualTo(step.name());
        assertThat(first.actions()).isEmpty();
        assertThat(first.transcriptId()).isNull();
        assertThat(first.transcriptionOffer()).isNull();
        assertThat(first.generationOffer()).isNull();
        assertThat(first.sourceRevisionId()).isEqualTo(REVISION);
        assertThat(first.stageVersion()).isEqualTo(7);
        assertThat(first.expiresAt()).isEqualTo(DEADLINE);
        assertThat(first.reuseUntil()).isEqualTo(step == Step.DEFINITIVE_FAILURE ? DEADLINE : null);
    }

    @Test
    void theOriginalExclusiveDeadlineOnlyExpiresUnconfirmedUse() {
        var before = DEADLINE.minusNanos(1);
        assertThat(read(BILINGUAL, before).actions()).containsExactly(Action.SELECT_TRACK);
        assertThat(read(new Offer(2, PRICE, false), before).actions()).containsExactly(Action.CONFIRM_TRANSCRIPTION);
        assertThat(read(Step.DEFINITIVE_FAILURE, UPLOAD.plusSeconds(4 * 3600)).reuseUntil()).isEqualTo(DEADLINE);
        for (var now : List.of(DEADLINE, DEADLINE.plusNanos(1))) {
            for (Stage pending : List.of(BILINGUAL, new Offer(2, PRICE, true), new Offer(2, PRICE, false),
                    Step.INSPECTING, Step.PROCESSING_UNAVAILABLE)) {
                var expired = read(pending, now);
                assertThat(expired.state()).isEqualTo(State.EXPIRED);
                assertThat(expired.actions()).isEmpty();
                assertThat(expired.tracks()).isEmpty();
                assertThat(expired.transcriptionOffer()).isNull();
            }
            assertThat(read(Step.DEFINITIVE_FAILURE, now).reuseUntil()).isNull();
            for (Step active : List.of(Step.TRANSCRIBING, Step.RECONCILIATION_PENDING, Step.PUBLISHING,
                    Step.PROVIDER_UNAVAILABLE, Step.CANCELLED)) {
                assertThat(read(active, now).state().name()).isEqualTo(active.name());
            }
            assertThat(read(DELIVERED, now).transcriptId()).isEqualTo(TRANSCRIPT);
            assertThat(read(WAITING, now).generationOffer().tokens()).isEqualTo(45);
        }
    }

    @Test
    void generationRequiresBothTheTranscriptSpecificOfferAndCurrentQuizAuthority() {
        var ordinary = service(snapshot(WAITING), DEADLINE, false).read(RECORDING);
        assertThat(ordinary).isEqualTo(read(DELIVERED, DEADLINE));
        assertThat(ordinary.state()).isEqualTo(State.DELIVERED);
        assertThat(ordinary.generationOffer()).isNull();
        assertThat(ordinary.actions()).isEmpty();
        var author = read(WAITING, DEADLINE);
        assertThat(author.state()).isEqualTo(State.AWAITING_GENERATION_CONFIRMATION);
        assertThat(author.transcriptId()).isEqualTo(TRANSCRIPT);
        assertThat(author.actions()).containsExactly(Action.CONFIRM_GENERATION);
        assertThat(author.generationOffer().offerId()).isEqualTo(WAITING.generation().offerId());
        assertThat(read(WAITING, DEADLINE)).isEqualTo(author);
    }

    @Test
    void rejectsUnknownOrContradictoryEvidenceWithoutInventingHistory() {
        for (var invalid : List.of(
                new Snapshot(2, SCOPE, SOURCE, REVISION, 7, DELIVERED),
                new Snapshot(1, SCOPE, SOURCE, REVISION, -1, WAITING),
                new Snapshot(1, SCOPE, SOURCE, UUID.randomUUID(), 7, WAITING),
                snapshot(null), snapshot(Step.EXPIRED), snapshot(new Published(null, null)),
                snapshot(new Published(TRANSCRIPT, new GenerationOffer(UUID.randomUUID(), UUID.randomUUID(), 45))),
                snapshot(new Published(TRANSCRIPT, new GenerationOffer(TRANSCRIPT, UUID.randomUUID(), 0))),
                snapshot(new Published(TRANSCRIPT, new GenerationOffer(TRANSCRIPT, null, 45))),
                snapshot(new Offer(0, PRICE, false)),
                snapshot(new Offer(2, price(UUID.randomUUID(), RECORDING, REVISION, UPLOAD), false)),
                snapshot(new Offer(2, price(ANNA, UUID.randomUUID(), REVISION, UPLOAD), false)),
                snapshot(new Offer(2, price(ANNA, RECORDING, UUID.randomUUID(), UPLOAD), false)),
                snapshot(new Offer(2, price(ANNA, RECORDING, REVISION, UPLOAD.minusSeconds(60)), false)))) {
            assertFailure(invalid, UPLOAD.plusSeconds(1000), Failure.UNAVAILABLE);
        }
        assertFailure(snapshot(new Offer(2, PRICE, false)), UPLOAD, Failure.UNAVAILABLE);
        assertFailure(snapshot(Step.INSPECTING), UPLOAD.minusNanos(1), Failure.UNAVAILABLE);
    }

    @Test
    void absentScopeForeignRecordingOrOwnerAreIndistinguishableFromMissing() {
        assertFailure(null, UPLOAD, Failure.NOT_FOUND);
        assertFailure(new Snapshot(1, null, SOURCE, REVISION, 7, DELIVERED), UPLOAD, Failure.NOT_FOUND);
        for (var other : List.of(new Source(UUID.randomUUID(), REVISION, ANNA, SCOPE, UPLOAD),
                new Source(RECORDING, REVISION, UUID.randomUUID(), SCOPE, UPLOAD),
                new Source(RECORDING, REVISION, ANNA, new Scope(UUID.randomUUID(), null), UPLOAD))) {
            assertFailure(new Snapshot(1, SCOPE, other, REVISION, 7, DELIVERED), UPLOAD, Failure.NOT_FOUND);
        }
    }

    @Test
    void trackChoicesCannotLeakRawMetadataOrInventMultipleOptions() {
        assertThatThrownBy(() -> new Track(-1, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Track(1, "private.wav")).isInstanceOf(IllegalArgumentException.class);
        var unknown = new Track(1, null);
        assertThatThrownBy(() -> new Selection(List.of(unknown))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Selection(List.of(unknown, new Track(1, "en"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assertFailure(Snapshot snapshot, Instant now, Failure reason) {
        assertThatThrownBy(() -> service(snapshot, now, true).read(RECORDING))
                .isInstanceOfSatisfying(ReadFailure.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(reason);
                    assertThat(failure.getCause()).isNull();
                    assertThat(failure.getMessage()).isEqualTo(reason.name());
                });
    }
}
