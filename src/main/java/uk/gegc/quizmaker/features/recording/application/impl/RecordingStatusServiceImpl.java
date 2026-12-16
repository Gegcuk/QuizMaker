package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus.*;
import uk.gegc.quizmaker.features.recording.application.RecordingRecoveryService;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader;
import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.*;
import uk.gegc.quizmaker.features.recording.application.RecordingStatusService;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@ConditionalOnProperty(name = RecordingStatusService.ENABLED, havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class RecordingStatusServiceImpl implements RecordingStatusService {
    private final TranscriptionAccess access;
    private final RecordingStateReader reader;
    private final Clock clock;
    private final RecordingRecoveryService recovery;

    @Override
    @Transactional // The current account and grant checks use locking reads.
    public RecordingStatus read(UUID recordingId) {
        try {
            if (recordingId == null) throw new ReadFailure(Failure.INVALID_ID);
            var actor = access.requireReader();
            var snapshot = reader.read(actor.userId(), recordingId)
                    .orElseThrow(() -> new ReadFailure(Failure.NOT_FOUND));
            var source = snapshot.source();
            if (!recordingId.equals(source.recordingId()) || !source.ownerId().equals(actor.userId())
                    || !source.scope().equals(snapshot.currentScope())) {
                throw new ReadFailure(Failure.NOT_FOUND);
            }
            boolean removed = recovery.requireCurrentAndCheckRemoval(snapshot);
            var result = project(snapshot, actor.quizCreator(), clock.instant(), removed);
            log.debug("Recording status outcome={}", result.state());
            return result;
        } catch (UnauthorizedException denied) {
            throw new ReadFailure(Failure.UNAUTHENTICATED);
        } catch (ForbiddenException denied) {
            throw new ReadFailure(Failure.FORBIDDEN);
        } catch (ReadFailure failure) {
            throw failure;
        } catch (RuntimeException unavailable) {
            // Do not pass private evidence or nested dependency exceptions through the transaction interceptor.
            throw new ReadFailure(Failure.UNAVAILABLE);
        }
    }

    private RecordingStatus project(Snapshot snapshot, boolean quizCreator, Instant now, boolean removed) {
        Source source = snapshot.source();
        if (snapshot.schemaVersion() != 1 || snapshot.stageVersion() < 0
                || !source.revisionId().equals(snapshot.stageRevisionId()) || now.isBefore(source.uploadedAt())) {
            throw new ReadFailure(Failure.UNAVAILABLE);
        }
        Instant expiry = source.uploadedAt().plus(Duration.ofHours(24));
        boolean expired = !now.isBefore(expiry);
        State state;
        Instant reuseUntil = null;
        List<AudioTrack> tracks = List.of();
        Price transcription = null;
        UUID transcriptId = null;
        Price generation = null;
        List<Action> actions = List.of();

        if (snapshot.stage() instanceof Selection selection) {
            state = expired ? State.EXPIRED : State.TRACK_SELECTION_REQUIRED;
            if (!expired) {
                tracks = selection.tracks().stream().map(t -> new AudioTrack(t.stream(), t.language())).toList();
                actions = List.of(Action.SELECT_TRACK);
            }
        } else if (snapshot.stage() instanceof Offer offer) {
            validateOffer(offer, source, now);
            if (expired) {
                state = State.EXPIRED;
            } else {
                transcription = new Price(offer.quote().offerId(), offer.quote().amount());
                state = offer.insufficientFunds() ? State.INSUFFICIENT_FUNDS : State.AWAITING_TRANSCRIPTION_CONFIRMATION;
                actions = List.of(offer.insufficientFunds() ? Action.TOP_UP : Action.CONFIRM_TRANSCRIPTION);
            }
        } else if (snapshot.stage() instanceof Published published) {
            transcriptId = published.transcriptId();
            if (transcriptId == null) throw new ReadFailure(Failure.UNAVAILABLE);
            state = State.DELIVERED;
            var offer = published.generation();
            if (quizCreator && offer != null) {
                if (!transcriptId.equals(offer.transcriptId()) || offer.offerId() == null || offer.tokens() < 1) {
                    throw new ReadFailure(Failure.UNAVAILABLE);
                }
                generation = new Price(offer.offerId(), offer.tokens());
                state = State.AWAITING_GENERATION_CONFIRMATION;
                actions = List.of(Action.CONFIRM_GENERATION);
            }
        } else if (snapshot.stage() instanceof Step step) {
            state = switch (step) {
                case INSPECTING -> expired ? State.EXPIRED : State.INSPECTING;
                case PROCESSING_UNAVAILABLE -> expired ? State.EXPIRED : State.PROCESSING_UNAVAILABLE;
                case EXPIRED -> {
                    if (!expired) throw new ReadFailure(Failure.UNAVAILABLE);
                    yield State.EXPIRED;
                }
                case DEFINITIVE_FAILURE -> {
                    if (!expired && !removed) reuseUntil = expiry;
                    yield State.DEFINITIVE_FAILURE;
                }
                case INVALID_SOURCE -> State.INVALID_SOURCE;
                case TRANSCRIBING -> State.TRANSCRIBING;
                case PROVIDER_UNAVAILABLE -> State.PROVIDER_UNAVAILABLE;
                case PUBLISHING -> State.PUBLISHING;
                case RECONCILIATION_PENDING -> State.RECONCILIATION_PENDING;
                case CANCELLED -> State.CANCELLED;
            };
        } else {
            throw new ReadFailure(Failure.UNAVAILABLE);
        }

        return new RecordingStatus(source.recordingId(), source.revisionId(), snapshot.stageVersion(), state,
                expiry, reuseUntil, tracks, transcription, transcriptId, generation, actions);
    }

    private void validateOffer(Offer offer, Source source, Instant now) {
        var quoted = offer.quote().source();
        if (!source.ownerId().equals(quoted.ownerId()) || !source.recordingId().equals(quoted.recordingId())
                || !source.revisionId().equals(quoted.sourceRevisionId()) || !source.uploadedAt().equals(quoted.uploadedAt())
                || offer.selectedStream() != quoted.audioStream() || now.isBefore(offer.quote().issuedAt())) {
            throw new ReadFailure(Failure.UNAVAILABLE);
        }
    }
}
