package uk.gegc.quizmaker.features.result.domain.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.*;

public interface ResultSelectionRepository {
    record Start(ScopeKey scope, UUID policySnapshotId, Instant startedAt, Instant deadline) { }
    record GradedSource(UUID attemptId, int basisPoints, Instant completedAt, long durationMicros, Instant gradedAt) { }
    record Projection(View view, boolean bestScoreTie) { }
    record Risk(RiskConsent consent, UUID scopeId, UUID cancellationId) { }

    Start start(UUID attemptId);
    GradedSource grade(UUID resultId);
    boolean hasGrade(UUID attemptId);
    String lockAttemptState(UUID attemptId);
    UUID lockScope(ScopeKey key);
    Optional<ScopeKey> scope(UUID scopeId, boolean write);
    Optional<Location> location(UUID resultId);
    Optional<Location> officialProjection(UUID resultId);
    Optional<Version> version(UUID resultId, long number);
    Optional<Version> event(UUID eventId);
    boolean earlyScoreEnabled(UUID attemptId);
    void recordEarlyScore(UUID resultId, UUID disclosureId);
    void insertFirst(UUID scopeId, Version version, GradedSource source);
    boolean insertVersion(Version version);
    Optional<Risk> risk(UUID attemptId);
    void insertRisk(UUID scopeId, RiskConsent consent, Instant startedAt);
    void settleRisk(UUID attemptId);
    void cancelRisk(UUID attemptId, UUID eventId);
    Projection read(UUID scopeId);
    boolean rebuild(UUID scopeId);
}
