package uk.gegc.quizmaker.features.attempt.domain.model.section;

import uk.gegc.quizmaker.features.attempt.domain.model.timing.AttemptTiming;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.require;

public record SectionTiming(int version, UUID attemptId, UUID formId, UUID sectionId, UUID eventId,
                            Instant eligibleAt, Instant breakEndsAt, Instant startsAt, Instant deadline) {
    public static final int VERSION = 1;

    public SectionTiming {
        require(version == VERSION, UNSUPPORTED);
        require(attemptId != null && formId != null && sectionId != null && eventId != null
                && AttemptTiming.isRepresentableTime(eligibleAt) && AttemptTiming.isRepresentableTime(startsAt)
                && AttemptTiming.isRepresentableTime(deadline) && deadline.isAfter(startsAt)
                && !startsAt.isBefore(eligibleAt), CORRUPT);
        require(breakEndsAt == null ? startsAt.equals(eligibleAt)
                : AttemptTiming.isRepresentableTime(breakEndsAt) && breakEndsAt.isAfter(eligibleAt)
                && !startsAt.isAfter(breakEndsAt), CORRUPT);
    }

    public static SectionTiming schedule(UUID attempt, UUID form, UUID section, Instant eligibleAt,
                                         Duration duration, Duration maximumBreak) {
        var start = automaticStart(eligibleAt, maximumBreak);
        var breakEndsAt = maximumBreak == null ? null : start;
        return new SectionTiming(VERSION, attempt, form, section, UUID.randomUUID(), eligibleAt, breakEndsAt,
                start, end(start, duration));
    }

    /** Deadline for a timed section when no participant continuation has shortened its break. */
    public static Instant automaticDeadline(Instant eligibleAt, Duration duration, Duration maximumBreak) {
        return end(automaticStart(eligibleAt, maximumBreak), duration);
    }

    private static Instant automaticStart(Instant eligibleAt, Duration maximumBreak) {
        return maximumBreak == null ? eligibleAt : end(eligibleAt, maximumBreak);
    }

    /** The first accepted continuation may shorten a break. A later request cannot move the clock. */
    public SectionTiming startEarly(Instant receivedAt) {
        require(!receivedAt.isBefore(eligibleAt), STALE);
        if (!receivedAt.isBefore(startsAt)) return this;
        require(startsAt.equals(breakEndsAt), CONFLICT);
        var duration = Duration.between(startsAt, deadline);
        return new SectionTiming(version, attemptId, formId, sectionId, eventId, eligibleAt, breakEndsAt,
                receivedAt, end(receivedAt, duration));
    }

    public void verifyPolicy(Duration duration, Duration maximumBreak) {
        require(Duration.between(startsAt, deadline).equals(duration)
                && (maximumBreak == null ? breakEndsAt == null : breakEndsAt != null
                && Duration.between(eligibleAt, breakEndsAt).equals(maximumBreak)), CORRUPT);
    }

    public Instant effectiveDeadline(Instant overall) {
        return overall != null && !overall.isAfter(deadline) ? overall : deadline;
    }

    private static Instant end(Instant start, Duration duration) {
        require(AttemptTiming.isRepresentableTime(start) && AttemptTiming.isRepresentableDuration(duration), CORRUPT);
        try {
            var end = start.plus(duration);
            require(AttemptTiming.isRepresentableTime(end), CORRUPT);
            return end;
        } catch (DateTimeException | ArithmeticException failure) {
            throw new SectionCommandException(CORRUPT);
        }
    }

    @Override public String toString() { return "SectionTiming[version=" + version + "]"; }
}
