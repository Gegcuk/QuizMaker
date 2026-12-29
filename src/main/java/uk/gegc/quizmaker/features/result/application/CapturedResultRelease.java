package uk.gegc.quizmaker.features.result.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import uk.gegc.quizmaker.features.result.domain.model.ResultRelease;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration;
import uk.gegc.quizmaker.features.result.domain.repository.ResultReleaseRepository;

import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.Reason.CORRUPT;
import static uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException.require;

/** The authoritative release check for disclosure, result selection and downstream consumers. */
public record CapturedResultRelease(ResultRelease release, Optional<ReleaseConfiguration> formalRule) {
    public static Optional<CapturedResultRelease> find(ResultReleaseRepository releases, UUID resultId, Instant gradedAt,
                                               BooleanSupplier assignmentBound) {
        var scheduled = releases.scheduledRule(resultId);
        var found = releases.find(resultId);
        if (found.isEmpty()) return Optional.empty();
        var release = found.get();
        require(!release.manual() || scheduled.isEmpty(), CORRUPT);
        var manual = release.manual() ? releases.manualRule(resultId) : Optional.<ReleaseConfiguration>empty();
        return validate(release, gradedAt, scheduled, manual, assignmentBound);
    }

    public static Optional<CapturedResultRelease> validate(ResultRelease release, Instant gradedAt,
            Optional<ReleaseConfiguration> scheduled, Optional<ReleaseConfiguration> manual,
            BooleanSupplier assignmentBound) {
        require(!release.releasedAt().isBefore(gradedAt), CORRUPT);
        if (scheduled.isPresent()) require(!release.releasedAt().isBefore(scheduled.get().schedule().instant()), CORRUPT);
        var formal = scheduled;
        if (release.manual()) {
            require(scheduled.isEmpty(), CORRUPT);
            formal = Optional.of(manual.orElseThrow(() -> new ResultReleaseException(CORRUPT)));
        }
        // Assignment results need the rule captured by the matching formal release.
        if (formal.isEmpty() && assignmentBound.getAsBoolean()) return Optional.empty();
        return Optional.of(new CapturedResultRelease(release, formal));
    }
}
