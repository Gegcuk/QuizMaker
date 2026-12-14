package uk.gegc.quizmaker.features.billing.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.billing.application.BillingProperties;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuote.Confirmation;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteAuthority;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteAuthority.State;
import uk.gegc.quizmaker.features.billing.application.TranscriptionQuoteService;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class TranscriptionQuoteServiceImpl implements TranscriptionQuoteService {
    private final BillingProperties properties;
    private final Clock clock;
    private final Optional<TranscriptionQuoteAuthority> authority;

    @Override
    public TranscriptionQuote quote(UUID recordingId) {
        Objects.requireNonNull(recordingId, "recordingId");
        State state = authorized(recordingId, reader -> reader.forQuote(recordingId));
        Instant now = liveTime(state);
        if (state.offer() != null) {
            return state.offer();
        }

        String configured = properties.getTranscription().getTokensPerMinute();
        if (configured == null) {
            throw new Rejected(Failure.RATE_MISSING);
        }
        try {
            return TranscriptionQuote.issue(state.source(), now, Long.parseLong(configured));
        } catch (ArithmeticException overflow) {
            throw new Rejected(Failure.PRICE_OVERFLOW);
        }
    }

    @Override
    public Decision confirm(Confirm command) {
        Objects.requireNonNull(command, "command");
        State state = authorized(command.recordingId(), reader -> reader.forConfirmation(command));
        TranscriptionQuote offer = state.offer();
        if (offer == null || !offer.offerId().equals(command.offerId())) {
            throw new Rejected(Failure.CONFLICT);
        }
        // Exact committed consent survives expiry. A new command cannot re-consume the offer.
        if (state.committed() != null) {
            if (!state.committed().commandId().equals(command.commandId())) {
                throw new Rejected(Failure.CONFLICT);
            }
            return new Decision(state.committed(), true);
        }
        return new Decision(new Confirmation(command.commandId(), offer, liveTime(state)), false);
    }

    private State authorized(UUID recordingId, Function<TranscriptionQuoteAuthority, Optional<State>> lookup) {
        var reader = authority.orElseThrow(() -> new Rejected(Failure.UNAVAILABLE));
        Optional<State> resolved;
        try {
            resolved = Objects.requireNonNull(lookup.apply(reader));
        } catch (RuntimeException unavailable) {
            // Do not propagate storage details or treat a failed receipt lookup as a fresh command.
            throw new Rejected(Failure.UNAVAILABLE);
        }
        State state = resolved.orElseThrow(() -> new Rejected(Failure.DENIED));
        if (!state.actorId().equals(state.source().ownerId())
                || !recordingId.equals(state.source().recordingId())) {
            throw new Rejected(Failure.DENIED);
        }
        if (state.committed() != null && !state.committed().quote().equals(state.offer())) {
            throw new Rejected(Failure.CONFLICT);
        }
        if (state.offer() != null && !state.offer().source().equals(state.source())) {
            throw new Rejected(Failure.STALE_SOURCE);
        }
        return state;
    }

    private Instant liveTime(State state) {
        // Read after resolving the authoritative state, including any wait for the stage owner's lock.
        Instant now = clock.instant();
        if (!now.isBefore(state.source().expiresAt())) {
            throw new Rejected(Failure.EXPIRED);
        }
        if (now.isBefore(state.source().uploadedAt())
                || (state.offer() != null && now.isBefore(state.offer().issuedAt()))) {
            throw new Rejected(Failure.STALE_SOURCE);
        }
        return now;
    }
}
