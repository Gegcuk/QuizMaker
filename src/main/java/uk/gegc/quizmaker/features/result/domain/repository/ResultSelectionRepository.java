package uk.gegc.quizmaker.features.result.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.result.domain.model.ResultSelection.*;

public interface ResultSelectionRepository {
    record Start(ScopeKey scope, UUID policySnapshotId, Instant startedAt, Instant deadline) { }
    record GradedSource(UUID attemptId, int basisPoints, Instant completedAt, long durationMicros, Instant gradedAt) { }
    record Projection(View view, boolean bestScoreTie) { }
    record Risk(RiskConsent consent, UUID scopeId, UUID cancellationId) { }

    Start start(UUID attemptId);
    Map<UUID, Start> starts(List<UUID> attemptIds);
    GradedSource grade(UUID resultId);
    Map<UUID, GradedSource> grades(List<UUID> resultIds);
    boolean hasGrade(UUID attemptId);
    String lockAttemptState(UUID attemptId);
    UUID lockScope(ScopeKey key);
    Map<ScopeKey, UUID> lockScopes(List<ScopeKey> orderedKeys);
    Optional<ScopeKey> scope(UUID scopeId, boolean write);
    Optional<Location> location(UUID resultId);
    Optional<Location> officialProjection(UUID resultId);
    Map<UUID, Location> locations(List<UUID> resultIds);
    Optional<Version> version(UUID resultId, long number);
    Optional<Version> latestVersion(UUID resultId);
    Optional<Version> event(UUID eventId);
    /** Compare the projection with immutable facts while holding the exact selection scope lock. */
    boolean matchesCurrentVersions(UUID scopeId);
    /** Predecessor captured by the latest settled risk retake, if its projected result is technically invalid. */
    Optional<UUID> restoredRiskPredecessor(UUID scopeId, UUID invalidatedResultId);
    boolean earlyScoreEnabled(UUID attemptId);
    List<UUID> earlyScoreAttempts(List<UUID> attemptIds);
    void recordEarlyScore(UUID resultId, UUID disclosureId);
    void insertFirst(UUID scopeId, Version version, GradedSource source);
    boolean insertVersion(Version version);
    Optional<Risk> risk(UUID attemptId);
    Map<UUID, Risk> risks(List<UUID> attemptIds);
    void insertRisk(UUID scopeId, RiskConsent consent, Instant startedAt);
    void settleRisk(UUID attemptId);
    void cancelRisk(UUID attemptId, UUID eventId);
    Projection read(UUID scopeId);
    boolean rebuild(UUID scopeId);
}
