package uk.gegc.quizmaker.features.conversion.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionDispatchAuthority.Withheld;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionTransport;

import java.io.IOException;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

import static uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.DispatchState.NOT_DISPATCHED;

public final class DefaultMediaTranscriptionService implements MediaTranscriptionService {
    private final Optional<PreparedAudioSource> source;
    private final Optional<TranscriptionDispatchAuthority> authority;
    private final TranscriptionTransport transport;
    private final Clock clock;
    private final MeterRegistry metrics;

    public DefaultMediaTranscriptionService(Optional<PreparedAudioSource> source,
                                            Optional<TranscriptionDispatchAuthority> authority,
                                            TranscriptionTransport transport, Clock clock, MeterRegistry metrics) {
        this.source = source;
        this.authority = authority;
        this.transport = transport;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    public Result transcribe(Request request) {
        Objects.requireNonNull(request, "request");
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Transcription requires a caller outside a transaction");
        }
        var timer = Timer.start();
        Result result = execute(request);
        try {
            String outcome = result.outcome() instanceof Failure failure ? failure.name()
                    : result.outcome() instanceof ProviderTranscript ? "TRANSCRIPT" : "UNKNOWN_ACCEPTANCE";
            timer.stop(metrics.timer("quizmaker.transcription.invocation",
                    "version", Integer.toString(CONTRACT_VERSION), "outcome", outcome,
                    "dispatch", result.dispatchState().name()));
        } catch (RuntimeException ignored) {
            // Losing telemetry must never lose a physical dispatch receipt.
        }
        return result;
    }

    private Result execute(Request request) {
        Invocation invocation = request.invocation();
        if (authority.isEmpty()) {
            return new Result(invocation, NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        }
        // A completed dispatch can outlive both the stage deadline and the prepared audio.
        try {
            Optional<Withheld> known = authority.get().lookup(request);
            if (known.isPresent()) {
                return checkedEvidence(request, known.get());
            }
        } catch (RuntimeException unavailable) {
            return new Result(invocation, NOT_DISPATCHED, Failure.TEMPORARY_FAILURE);
        }
        if (!clock.instant().isBefore(request.deadline())) {
            return new Result(invocation, NOT_DISPATCHED, Failure.DEADLINE_BEFORE_DISPATCH);
        }
        if (!transport.supports(request)) {
            return new Result(invocation, NOT_DISPATCHED, Failure.INVALID_INPUT);
        }
        if (source.isEmpty() || !transport.configured()) {
            return new Result(invocation, NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        }

        byte[] bytes;
        Format format;
        try {
            var prepared = source.get().open(request);
            if (prepared.isEmpty()) {
                return new Result(invocation, NOT_DISPATCHED, Failure.INVALID_INPUT);
            }
            try (var audio = prepared.get()) {
                if (!audio.chunk().equals(request.chunk())) {
                    return new Result(invocation, NOT_DISPATCHED, Failure.INVALID_INPUT);
                }
                format = audio.format();
                bytes = new byte[Math.toIntExact(request.chunk().encodedBytes())];
                int count = audio.stream().readNBytes(bytes, 0, bytes.length);
                if (count != bytes.length || audio.stream().read() != -1) {
                    return new Result(invocation, NOT_DISPATCHED, Failure.INVALID_INPUT);
                }
            }
        } catch (IOException unavailable) {
            return new Result(invocation, NOT_DISPATCHED, Failure.TEMPORARY_FAILURE);
        } catch (RuntimeException invalid) {
            return new Result(invocation, NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        }

        if (!clock.instant().isBefore(request.deadline())) {
            return new Result(invocation, NOT_DISPATCHED, Failure.DEADLINE_BEFORE_DISPATCH);
        }
        if (Thread.currentThread().isInterrupted()) {
            return new Result(invocation, NOT_DISPATCHED, Failure.CANCELLED_BEFORE_DISPATCH);
        }
        return dispatch(request, format, bytes);
    }

    private Result dispatch(Request request, Format format, byte[] bytes) {
        Invocation invocation = request.invocation();
        TranscriptionDispatchAuthority.Decision decision;
        try {
            decision = authority.get().claim(request);
        } catch (RuntimeException unavailable) {
            return new Result(invocation, NOT_DISPATCHED, Failure.TEMPORARY_FAILURE);
        }
        if (decision instanceof Withheld stopped) {
            return checkedEvidence(request, stopped);
        }
        if (decision != TranscriptionDispatchAuthority.Permit.GRANTED) {
            return new Result(invocation, NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        }
        return transport.send(request, format, bytes);
    }

    private static Result checkedEvidence(Request request, Withheld stopped) {
        if (!request.equals(stopped.request()) || !request.invocation().equals(stopped.evidence().invocation())) {
            return new Result(request.invocation(), NOT_DISPATCHED, Failure.PERMANENT_FAILURE);
        }
        return stopped.evidence();
    }
}
