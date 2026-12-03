package uk.gegc.quizmaker.features.result.domain.model.notification;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

public record ResultNoticeMail(UUID id, UUID eventId, UUID recipientId, UUID groupId, Channel channel,
        Instant eventAt, long sourceVersion, State state, Instant nextDue, Instant retryUntil,
        Instant lastAttemptAt, UUID claimId, Instant endedAt, boolean suppressed) {
    public enum Channel { SCORE, CERTIFICATE }
    public enum State {
        PENDING, CLAIMED, SENDING, UNKNOWN, ACCEPTED, PERMANENT_FAILURE, INVALID_CONTENT, EXHAUSTED, CANCELLED, MANUAL_FAILED
    }
    public enum Outcome { ACCEPTED, TEMPORARY_FAILURE, PERMANENT_FAILURE, UNKNOWN }

    public static ResultNoticeMail pending(UUID eventId, UUID recipientId, UUID groupId, Channel channel,
                                           Instant occurredAt, long sourceVersion, Instant now) {
        return new ResultNoticeMail(eventId, eventId, recipientId, groupId, channel, occurredAt, sourceVersion,
                State.PENDING, now, null, null, null, null, false);
    }

    public boolean newerThan(ResultNoticeMail previous) {
        return sourceVersion > previous.sourceVersion;
    }

    public ResultNoticeMail consolidate(ResultNoticeMail newer) {
        var deadline = retryUntil == null ? null : later(retryUntil, newer.eventAt.plus(7, ChronoUnit.DAYS));
        return new ResultNoticeMail(id, newer.eventId, recipientId, groupId, channel, newer.eventAt, newer.sourceVersion,
                State.PENDING, nextDue, deadline, lastAttemptAt, null, null, suppressed);
    }

    public ResultNoticeMail claim(UUID token, Instant now) {
        return change(State.CLAIMED, nextDue == null ? now : nextDue, retryUntil, lastAttemptAt, token, null, suppressed);
    }

    public ResultNoticeMail startHandoff(Instant now) {
        return change(State.SENDING, null, retryUntil, now, claimId, null, false);
    }

    public ResultNoticeMail cancel(Instant now) {
        return switch (state) {
            case CLAIMED, SENDING, UNKNOWN -> change(state, nextDue, retryUntil, lastAttemptAt, claimId, null, true);
            case PENDING, EXHAUSTED -> finish(State.CANCELLED, now);
            default -> this;
        };
    }

    public boolean unresolved() { return state == State.SENDING || state == State.UNKNOWN; }

    public boolean expired(Instant now) {
        return retryUntil != null && now.isAfter(retryUntil);
    }

    public ResultNoticeMail cancelBeforeHandoff(Instant now) { return finish(State.CANCELLED, now); }

    public ResultNoticeMail invalidContent(Instant now) { return finish(State.INVALID_CONTENT, now); }

    public ResultNoticeMail exhaust(Instant now) {
        return finish(State.EXHAUSTED, now);
    }

    public ResultNoticeMail complete(Outcome outcome, boolean manual, Instant now) {
        return switch (outcome) {
            case UNKNOWN -> change(State.UNKNOWN, null, retryUntil, lastAttemptAt, claimId, null, suppressed);
            case ACCEPTED -> finish(State.ACCEPTED, now);
            case PERMANENT_FAILURE -> finish(State.PERMANENT_FAILURE, now);
            case TEMPORARY_FAILURE -> temporaryFailure(manual, now);
        };
    }

    private ResultNoticeMail temporaryFailure(boolean manual, Instant now) {
        if (suppressed) return finish(State.CANCELLED, now);
        if (manual) return finish(State.MANUAL_FAILED, now);
        var anchor = lastAttemptAt;
        var deadline = retryUntil == null ? anchor.plus(7, ChronoUnit.DAYS) : retryUntil;
        var next = later(now, anchor.plus(1, ChronoUnit.DAYS));
        if (next.isAfter(deadline)) {
            return change(State.EXHAUSTED, null, deadline, lastAttemptAt, null, now, false);
        }
        return change(State.PENDING, next, deadline, lastAttemptAt, null, null, false);
    }

    private ResultNoticeMail finish(State status, Instant now) {
        return change(status, null, retryUntil, lastAttemptAt, null, now, suppressed);
    }

    private ResultNoticeMail change(State status, Instant due, Instant deadline, Instant attempted, UUID claim,
                                    Instant ended, boolean cancelled) {
        return new ResultNoticeMail(id, eventId, recipientId, groupId, channel, eventAt, sourceVersion, status,
                due, deadline, attempted, claim, ended, cancelled);
    }

    private static Instant later(Instant first, Instant second) {
        return first.isAfter(second) ? first : second;
    }

    @Override public String toString() { return "ResultNoticeMail[channel=" + channel + ",state=" + state + "]"; }
}
