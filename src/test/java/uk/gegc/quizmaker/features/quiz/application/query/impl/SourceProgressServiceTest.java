package uk.gegc.quizmaker.features.quiz.application.query.impl;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationStatus;
import uk.gegc.quizmaker.features.quiz.application.query.LinkFetchStateReader;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress.Activity;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress.FetchState;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgress.Step;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService.Failure;
import uk.gegc.quizmaker.features.quiz.application.query.SourceProgressService.ReadFailure;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationJob;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus.Action;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus.State;
import uk.gegc.quizmaker.features.recording.application.RecordingRecoveryService;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.*;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingStatusServiceImpl;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class SourceProgressServiceTest {
    private final UUID anna = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final UUID revision = UUID.randomUUID();
    private final Instant upload = Instant.parse("2026-12-14T14:00:00Z");
    private final Instant expiry = Instant.parse("2026-12-15T14:00:00Z");
    private final Scope scope = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private final Source source = new Source(id, revision, anna, scope, upload);
    private final TranscriptionAccess access = mock(TranscriptionAccess.class);
    private final AuthenticatedUserLookup users = mock(AuthenticatedUserLookup.class);
    private final LinkFetchStateReader.Scope tenant = new LinkFetchStateReader.Scope(scope.installationId(), scope.organizationId());
    private final AtomicReference<Snapshot> stored = new AtomicReference<>();

    private SourceProgressService progress(Instant now) {
        when(access.requireReader()).thenReturn(new TranscriptionAccess.Reader(anna, true));
        RecordingStateReader reader = (actor, requested) -> {
            assertThat(actor).isEqualTo(anna);
            assertThat(requested).isEqualTo(id);
            return Optional.ofNullable(stored.get());
        };
        return new SourceProgressServiceImpl(new RecordingStatusServiceImpl(access, reader,
                Clock.fixed(now, ZoneOffset.UTC), mock(RecordingRecoveryService.class)), null, users);
    }

    private void commit(long version, Stage stage) {
        stored.set(new Snapshot(1, scope, source, revision, version, stage));
    }

    @ParameterizedTest
    @CsvSource({
            "INSPECTING, RECORDING_INTAKE, RUNNING",
            "INVALID_SOURCE, RECORDING_INTAKE, FAILED",
            "PROCESSING_UNAVAILABLE, RECORDING_INTAKE, UNAVAILABLE",
            "TRANSCRIBING, TRANSCRIPTION, RUNNING",
            "PROVIDER_UNAVAILABLE, TRANSCRIPTION, UNAVAILABLE",
            "PUBLISHING, TRANSCRIPTION, RUNNING",
            "RECONCILIATION_PENDING, TRANSCRIPTION, RECONCILING",
            "CANCELLED, TRANSCRIPTION, CANCELLED",
            "DEFINITIVE_FAILURE, TRANSCRIPTION, FAILED",
            "EXPIRED, RECORDING_INTAKE, EXPIRED"
    })
    void reconstructedReadPreservesVersionAndExactOutcomeWithoutInferringDelivery(
            RecordingStateReader.Step state, Step step, Activity activity) {
        commit(7, state);
        Instant now = state == RecordingStateReader.Step.EXPIRED ? expiry : upload.plusSeconds(14400);
        var first = progress(now).recording(id);
        assertThat(progress(now).recording(id)).isEqualTo(first);
        assertThat(first.step()).isEqualTo(step);
        assertThat(first.activity()).isEqualTo(activity);
        assertThat(first.status().state().name()).isEqualTo(state.name());
        assertThat(first.status().stageVersion()).isEqualTo(7);
        assertThat(first.status().sourceRevisionId()).isEqualTo(revision);
        assertThat(first.status().actions()).isEmpty();
        assertThat(first.status().transcriptId()).isNull();
        assertThat(first.status().generationOffer()).isNull();
        assertThat(first.status().reuseUntil()).isEqualTo(state == RecordingStateReader.Step.DEFINITIVE_FAILURE ? expiry : null);
    }

    @Test
    void reconnectAfterTopUpKeepsTheSelectedOfferAndExclusiveDeadline() {
        commit(2, new Selection(List.of(new Track(0, "en"), new Track(2, "es"))));
        var query = progress(upload.plusSeconds(1800));
        var selection = query.recording(id);
        assertThat(selection.step()).isEqualTo(Step.RECORDING_INTAKE);
        assertThat(selection.activity()).isEqualTo(Activity.ACTION_REQUIRED);
        assertThat(selection.status().tracks()).extracting(t -> t.stream()).containsExactly(0, 2);
        assertThat(selection.status().actions()).containsExactly(Action.SELECT_TRACK);
        assertThat(selection.status().transcriptionOffer()).isNull();

        var quote = TranscriptionQuote.issue(new TranscriptionQuote.Source(anna, id, revision, 2,
                new AudioDuration(1820, 1), upload, expiry), upload.plusSeconds(900), 10);
        commit(3, new Offer(2, quote, true));
        var low = query.recording(id);
        assertThat(low.step()).isEqualTo(Step.TRANSCRIPTION);
        assertThat(low.activity()).isEqualTo(Activity.ACTION_REQUIRED);
        assertThat(low.status().state()).isEqualTo(State.INSUFFICIENT_FUNDS);
        assertThat(low.status().stageVersion()).isEqualTo(3);
        assertThat(low.status().actions()).containsExactly(Action.TOP_UP);
        assertThat(low.status().transcriptionOffer().tokens()).isEqualTo(304);
        assertThat(low.status().transcriptionOffer().offerId()).isEqualTo(quote.offerId());
        assertThat(low.status().expiresAt()).isEqualTo(expiry);
        var reconnected = progress(expiry.minusSeconds(60));
        assertThat(reconnected.recording(id)).isEqualTo(low);

        commit(4, new Offer(2, quote, false));
        var ready = reconnected.recording(id);
        assertThat(ready.step()).isEqualTo(Step.TRANSCRIPTION);
        assertThat(ready.activity()).isEqualTo(Activity.ACTION_REQUIRED);
        assertThat(ready.status().state()).isEqualTo(State.AWAITING_TRANSCRIPTION_CONFIRMATION);
        assertThat(ready.status().stageVersion()).isEqualTo(4);
        assertThat(ready.status().transcriptionOffer()).isEqualTo(low.status().transcriptionOffer());
        assertThat(ready.status().expiresAt()).isEqualTo(expiry);
        assertThat(ready.status().actions()).containsExactly(Action.CONFIRM_TRANSCRIPTION);
        assertThat(progress(expiry.minusNanos(1)).recording(id)).isEqualTo(ready);
        for (Instant now : List.of(expiry, expiry.plusNanos(1))) {
            var expired = progress(now).recording(id);
            assertThat(expired.activity()).isEqualTo(Activity.EXPIRED);
            assertThat(expired.status().actions()).isEmpty();
            assertThat(expired.status().transcriptionOffer()).isNull();
        }
        commit(5, RecordingStateReader.Step.DEFINITIVE_FAILURE);
        assertThat(progress(expiry).recording(id).status().reuseUntil()).isNull();
        commit(6, RecordingStateReader.Step.TRANSCRIBING);
        assertThat(progress(expiry).recording(id).activity()).isEqualTo(Activity.RUNNING);
    }

    @Test
    void publicationAndSeparateConsentRemainDistinctEvenAfterOriginalExpiryAndRestart() {
        UUID transcript = UUID.randomUUID();
        var offer = new GenerationOffer(transcript, UUID.randomUUID(), 45);
        commit(8, new Published(transcript, null));
        var delivered = progress(expiry).recording(id);
        assertThat(delivered.step()).isEqualTo(Step.TRANSCRIPTION);
        assertThat(delivered.activity()).isEqualTo(Activity.SUCCEEDED);
        assertThat(delivered.status().transcriptId()).isEqualTo(transcript);
        assertThat(delivered.status().actions()).isEmpty();
        commit(9, new Published(transcript, offer));
        var waiting = progress(expiry).recording(id);
        assertThat(progress(expiry).recording(id)).isEqualTo(waiting);
        assertThat(waiting.step()).isEqualTo(Step.GENERATION_CONFIRMATION);
        assertThat(waiting.activity()).isEqualTo(Activity.ACTION_REQUIRED);
        assertThat(waiting.status().state()).isEqualTo(State.AWAITING_GENERATION_CONFIRMATION);
        assertThat(waiting.status().transcriptId()).isEqualTo(transcript);
        assertThat(waiting.status().generationOffer().tokens()).isEqualTo(45);
        assertThat(waiting.status().actions()).containsExactly(Action.CONFIRM_GENERATION);
        assertThat(waiting.toString()).doesNotContain(transcript.toString(), offer.offerId().toString(), id.toString());
    }

    @Test
    void inconsistentOrMissingRecordingEvidenceCannotBecomeAnActionableUpdate() {
        var service = progress(upload);
        expect(Failure.INVALID_ID, () -> service.recording(null));
        expect(Failure.NOT_FOUND, () -> service.recording(id));
        stored.set(new Snapshot(1, scope, source, UUID.randomUUID(), 5, new Published(UUID.randomUUID(), null)));
        expect(Failure.UNAVAILABLE, () -> service.recording(id));
        stored.set(new Snapshot(77, scope, source, revision, 5, RecordingStateReader.Step.CANCELLED));
        expect(Failure.UNAVAILABLE, () -> service.recording(id));
    }

    @ParameterizedTest
    @CsvSource({"PENDING, QUEUED, 0, 0", "PROCESSING, RUNNING, 42.817, 42.82", "PROCESSING, RUNNING, 100, 99",
            "FAILED, FAILED, 100, 99", "CANCELLED, CANCELLED, 14, 14", "COMPLETED, SUCCEEDED, 90, 100"})
    void onlyGenerationCarriesTheExistingBoundedTaskPercentage(GenerationStatus status, Activity activity,
                                                               double raw, double expected) {
        var job = new QuizGenerationJob();
        job.setId(id);
        job.setStatus(status);
        job.setProgressPercentage(raw);
        var authorized = QuizGenerationStatus.fromEntity(job);
        var result = new SourceProgressServiceImpl(null, null, users).generation(authorized);
        assertThat(result.jobId()).isEqualTo(id);
        assertThat(result.step()).isEqualTo(Step.GENERATION);
        assertThat(result.activity()).isEqualTo(activity);
        assertThat(result.status()).isEqualTo(status);
        assertThat(result.progressPercentage()).isEqualTo(expected).isEqualTo(authorized.progressPercentage());
        assertThat(result.toString()).doesNotContain(id.toString());
        verifyNoInteractions(users, access);
    }

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    private void signIn() {
        var principal = User.withUsername("anna").password(UUID.randomUUID().toString()).roles("USER").build();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities()));
        when(users.findActiveUserId("anna")).thenReturn(Optional.of(anna));
    }

    private LinkFetchStateReader.Snapshot fetch(long version, FetchState state) {
        return new LinkFetchStateReader.Snapshot(1, anna, tenant, tenant, revision, revision, id, version, state);
    }

    @ParameterizedTest
    @CsvSource({"FETCHING, RUNNING", "INVALID_SOURCE, FAILED", "UNAVAILABLE, UNAVAILABLE", "FETCHED, SUCCEEDED"})
    void fetchReadsOnlyTheAuthorizedCommittedRevision(FetchState state, Activity expected) {
        signIn();
        var current = new AtomicReference<>(fetch(3, FetchState.FETCHING));
        LinkFetchStateReader reader = (actor, requested) -> {
            assertThat(actor).isEqualTo(anna);
            assertThat(requested).isEqualTo(id);
            return Optional.of(current.get());
        };
        var query = new SourceProgressServiceImpl(null, reader, users);
        assertThat(query.fetch(id).activity()).isEqualTo(Activity.RUNNING);
        current.set(fetch(4, state));
        var result = query.fetch(id);
        assertThat(result.step()).isEqualTo(Step.FETCH);
        assertThat(result.activity()).isEqualTo(expected);
        assertThat(result.sourceRevisionId()).isEqualTo(revision);
        assertThat(result.fetchId()).isEqualTo(id);
        assertThat(result.stageVersion()).isEqualTo(4);
        assertThat(result.state()).isEqualTo(state);
        assertThat(new SourceProgressServiceImpl(null, reader, users).fetch(id)).isEqualTo(result);
        verify(users, times(3)).findActiveUserId("anna");
        verifyNoInteractions(access);
    }

    @Test
    void fetchRechecksActorPermissionAndScopeAndRejectsContradictoryFacts() {
        var current = new AtomicReference<LinkFetchStateReader.Snapshot>();
        LinkFetchStateReader reader = (actor, requested) -> Optional.ofNullable(current.get());
        var query = new SourceProgressServiceImpl(null, reader, users);
        expect(Failure.INVALID_ID, () -> query.fetch(null));
        expect(Failure.UNAUTHENTICATED, () -> query.fetch(id));
        signIn();
        expect(Failure.NOT_FOUND, () -> query.fetch(id));
        var other = UUID.randomUUID();
        for (var different : List.of(new LinkFetchStateReader.Scope(tenant.installationId(), other),
                new LinkFetchStateReader.Scope(other, tenant.organizationId()))) {
            current.set(new LinkFetchStateReader.Snapshot(1, anna, tenant, different, revision, revision,
                    id, 1, FetchState.FETCHED));
            expect(Failure.NOT_FOUND, () -> query.fetch(id));
        }
        current.set(new LinkFetchStateReader.Snapshot(1, other, tenant, tenant, revision, revision, id, 1, FetchState.FETCHED));
        expect(Failure.NOT_FOUND, () -> query.fetch(id));
        current.set(new LinkFetchStateReader.Snapshot(1, anna, tenant, tenant, revision, revision, other, 1, FetchState.FETCHED));
        expect(Failure.NOT_FOUND, () -> query.fetch(id));
        current.set(new LinkFetchStateReader.Snapshot(1, anna, tenant, tenant, revision, other, id, 1, FetchState.FETCHED));
        expect(Failure.UNAVAILABLE, () -> query.fetch(id));
        current.set(new LinkFetchStateReader.Snapshot(2, anna, tenant, tenant, revision, revision, id, 1, FetchState.FETCHED));
        expect(Failure.UNAVAILABLE, () -> query.fetch(id));
        current.set(fetch(-1, FetchState.FETCHED));
        expect(Failure.UNAVAILABLE, () -> query.fetch(id));
        current.set(fetch(7, null));
        expect(Failure.UNAVAILABLE, () -> query.fetch(id));
        current.set(fetch(8, FetchState.FETCHED));
        assertThat(query.fetch(id).activity()).isEqualTo(Activity.SUCCEEDED);
        var denied = new SourceProgressServiceImpl(null, (actor, requested) -> {
            throw new AccessDeniedException("private-scope");
        }, users);
        expect(Failure.FORBIDDEN, () -> denied.fetch(id));
        when(users.findActiveUserId("anna")).thenReturn(Optional.empty());
        expect(Failure.FORBIDDEN, () -> query.fetch(id));
    }

    @Test
    void missingReadersAreUnavailableAndNeverFallBackToAJob() {
        var query = new SourceProgressServiceImpl(null, null, users);
        expect(Failure.UNAVAILABLE, () -> query.fetch(id));
        expect(Failure.UNAVAILABLE, () -> query.recording(id));
        expect(Failure.UNAVAILABLE, () -> query.generation(null));
        verifyNoInteractions(users);
    }

    @Test
    void diagnosticsContainOnlyStepAndActivityOnRepeatedReadsAndAnOutageHasNoPrivateCause() {
        signIn();
        var snapshot = fetch(3, FetchState.FETCHED);
        var logger = (Logger) LoggerFactory.getLogger(SourceProgressServiceImpl.class);
        var original = logger.getLevel();
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        logger.setLevel(Level.DEBUG);
        try {
            var query = new SourceProgressServiceImpl(null, (actor, requested) -> Optional.of(snapshot), users);
            var result = query.fetch(id);
            assertThat(query.fetch(id)).isEqualTo(result);
            var failed = new SourceProgressServiceImpl(null, (actor, requested) -> {
                throw new IllegalStateException("private-url", new IllegalArgumentException("private-source"));
            }, users);
            expect(Failure.UNAVAILABLE, () -> failed.fetch(id));
            var typed = new SourceProgressServiceImpl(null, (actor, requested) -> {
                var failure = new ReadFailure(Failure.FORBIDDEN);
                failure.initCause(new IllegalStateException("private-url"));
                failure.addSuppressed(new IllegalArgumentException("private-source"));
                throw failure;
            }, users);
            expect(Failure.FORBIDDEN, () -> typed.fetch(id));
            var messages = captured.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).containsSubsequence("Source progress step=FETCH activity=SUCCEEDED",
                    "Source progress step=FETCH activity=SUCCEEDED", "Source progress read failure=UNAVAILABLE",
                    "Source progress read failure=FORBIDDEN");
            assertThat(captured.list).allMatch(event -> event.getThrowableProxy() == null);
            for (String sensitive : List.of(result.fetchId().toString(), result.sourceRevisionId().toString(),
                    anna.toString(), tenant.installationId().toString(), "private-url", "private-source")) {
                assertThat(messages).noneMatch(m -> m.contains(sensitive));
                assertThat(snapshot.toString()).doesNotContain(sensitive);
                assertThat(result.toString()).doesNotContain(sensitive);
            }
        } finally {
            logger.detachAppender(captured);
            logger.setLevel(original);
            captured.stop();
        }
    }

    private static void expect(Failure reason, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ReadFailure.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure.getMessage()).isEqualTo(reason.name());
            assertThat(failure.getCause()).isNull();
            assertThat(failure.getSuppressed()).isEmpty();
        });
    }
}
