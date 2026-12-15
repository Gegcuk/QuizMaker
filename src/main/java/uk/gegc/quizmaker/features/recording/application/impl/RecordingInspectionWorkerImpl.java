package uk.gegc.quizmaker.features.recording.application.impl;

import lombok.RequiredArgsConstructor;
import org.apache.commons.io.input.BoundedInputStream;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery;
import uk.gegc.quizmaker.features.conversion.application.AudioTrackDiscovery.Track;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Failure;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Verified;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;
import uk.gegc.quizmaker.features.recording.application.RecordingInspectionWorker;
import uk.gegc.quizmaker.features.recording.application.RecordingStorage;
import uk.gegc.quizmaker.features.recording.application.impl.RecordingInspectionLocks.Locked;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingInspectionRepository.Job;
import uk.gegc.quizmaker.features.recording.domain.repository.RecordingSourceRepository.Key;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingInspectionService.State.*;

@Service
@RequiredArgsConstructor
public class RecordingInspectionWorkerImpl implements RecordingInspectionWorker {
    private static final Duration PUBLICATION_WINDOW = Duration.ofSeconds(30);

    private record Claim(Job job, Instant decoderDeadline) {}

    private final RecordingTransactions transactions;
    private final RecordingInspectionLocks locks;
    private final RecordingInspectionRepository inspections;
    private final Optional<RecordingStorage> storage;
    private final AudioTrackDiscovery discovery;
    private final RecordingInspector inspector;
    private final RecordingLimitsProperties limits;
    private final RecordingMetrics metrics;
    private final Clock clock;

    @Override public Batch inspect(Cursor after, int limit) {
        if (limit < 1 || after != null && (after.dueAt() == null || after.sequence() < 1)) {
            throw new Rejected(INVALID_INPUT);
        }
        int page = Math.min(limit, 100);
        var candidates = transactions.run(() -> inspections.due(after, clock.instant(), page + 1));
        metrics.inspections(candidates.size());
        int count = Math.min(page, candidates.size());
        int published = 0;
        for (int i = 0; i < count; i++) {
            Key key = candidates.get(i).key();
            long start = System.nanoTime();
            String outcome;
            try {
                Claim claim = transactions.run(() -> claim(key));
                Job job = claim.job();
                Job result = process(key, job, claim.decoderDeadline());
                transactions.run(() -> {
                    Locked locked = current(key, job);
                    locks.publish(locked, result);
                    // A blocked write can cross the lease even while the claim token is unchanged.
                    requireLiveClaim(job);
                    return null;
                });
                published++;
                outcome = result.state().name();
            } catch (Rejected rejected) {
                outcome = rejected.reason().name();
            }
            metrics.inspected(outcome, System.nanoTime() - start);
        }
        Cursor next = candidates.size() > page ? candidates.get(count - 1).cursor() : null;
        return new Batch(next, count, published);
    }

    private Claim claim(Key key) {
        Locked locked = locks.worker(key);
        Job job = locked.job();
        var now = clock.instant();
        if (job.state() != INSPECTING || job.until() != null && now.isBefore(job.until())) throw new Rejected(BUSY);
        var expiry = locked.row().receipt().expiresAt();
        // Both passes share the local budget. Keep the claim live long enough to commit a timeout.
        Instant deadline = now.plus(limits.stageBudget());
        Instant until = deadline.plus(PUBLICATION_WINDOW);
        Job claimed = job.claim(UUID.randomUUID(), until.isBefore(expiry) ? until : expiry);
        inspections.save(key.revision(), claimed);
        return new Claim(claimed, deadline.isBefore(expiry) ? deadline : expiry);
    }

    private Locked current(Key key, Job claimed) {
        Locked locked = locks.worker(key);
        if (!claimed.equals(locked.job())) throw new Rejected(CONFLICT);
        requireLiveClaim(claimed);
        return locked;
    }

    private void requireLiveClaim(Job claimed) {
        if (!clock.instant().isBefore(claimed.until())) throw new Rejected(CONFLICT);
    }

    private Job process(Key key, Job job, Instant decoderDeadline) {
        try (var guard = storage.orElseThrow().tryAcquire(key.revision()).orElse(null)) {
            if (guard == null) {
                // A live reader (including a superseded selection) still holds this generation.
                transactions.run(() -> {
                    current(key, job);
                    inspections.save(key.revision(), job.claim(null, null));
                    return null;
                });
                throw new Rejected(BUSY);
            }
            List<Track> tracks = job.tracks();
            if (tracks.isEmpty()) {
                try (var input = guard.open()) {
                    long bytes = check(key, job);
                    var measured = measure(input, bytes);
                    var result = discovery.discover(job.media().format(), job.media().mime(), decoderDeadline, measured);
                    if (measured.getCount() != bytes) return unavailable(job);
                    if (result.failure() != null) return failed(job, tracks, null, result.failure());
                    if (result.bytes() != bytes) return unavailable(job);
                    tracks = result.tracks();
                }
                if (tracks.size() > 1) return job.finish(TRACK_SELECTION_REQUIRED, tracks, null, null);
            }
            int stream = job.stream() == null ? tracks.get(0).stream() : job.stream();
            try (InputStream input = guard.open()) {
                long bytes = check(key, job);
                var request = new RecordingInspector.Request(job.media().format(), job.media().mime(), stream, decoderDeadline);
                var measured = measure(input, bytes);
                var result = inspector.inspect(request, measured);
                if (measured.getCount() != bytes) return unavailable(job);
                if (result instanceof Failure failure) return failed(job, tracks, stream, failure);
                Verified verified = (Verified) result;
                if (verified.measuredBytes() != bytes || verified.audioStream() != stream
                        || verified.format() != request.format() || !request.mime().equals(verified.mime())) {
                    return unavailable(job);
                }
                return job.finish(READY, tracks, stream, verified.duration());
            }
        } catch (Rejected rejected) {
            throw rejected;
        } catch (IOException | RuntimeException unavailable) {
            return unavailable(job);
        }
    }

    // Both passes stage to EOF. Count independently of the decoder verdict, including a rejected input.
    // One extra byte distinguishes an oversized storage read from a complete admitted revision.
    private static BoundedInputStream measure(InputStream input, long expected) throws IOException {
        return BoundedInputStream.builder().setInputStream(input).setMaxCount(expected + 1)
                .setPropagateClose(false).get();
    }

    private long check(Key key, Job job) {
        return transactions.run(() -> current(key, job).row().receipt().bytes());
    }

    private Job failed(Job job, List<Track> tracks, Integer selected, Failure failure) {
        return switch (failure) {
            case INVALID_SOURCE, DURATION_LIMIT_EXCEEDED, BYTE_LIMIT_EXCEEDED, UNSUPPORTED_TYPE, INVALID_UPLOAD -> {
                List<Track> remaining = tracks.stream().filter(t -> selected == null || t.stream() != selected).toList();
                yield job.finish(remaining.isEmpty() ? INVALID_SOURCE : TRACK_SELECTION_REQUIRED, remaining, null, null);
            }
            default -> unavailable(job);
        };
    }

    private Job unavailable(Job job) {
        return job.finish(PROCESSING_UNAVAILABLE, job.tracks(), job.stream(), null);
    }
}
