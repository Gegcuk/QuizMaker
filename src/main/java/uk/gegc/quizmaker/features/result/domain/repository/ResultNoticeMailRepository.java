package uk.gegc.quizmaker.features.result.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;

public interface ResultNoticeMailRepository {
    record Due(UUID id, UUID eventId, Instant nextDue, long turn) {}

    Optional<ResultNoticeMail> find(UUID id);
    Optional<ResultNoticeMail> tryLockDelivery(UUID id);
    Optional<ResultNoticeMail> latest(UUID user, Channel channel, UUID groupId);
    List<Due> due(Instant now, int limit, List<UUID> visited);
    void yieldPosition(Due candidate, Instant at);
    Optional<Instant> oldestDue(Channel channel, Instant now);
    void cancelChannel(UUID user, Channel channel, Instant at);
    Optional<Instant> enabledSince(UUID user, Channel channel);
    void setPreference(UUID user, Channel channel, Instant enabledAt);
    void lockHandoff(UUID user, Channel channel);
    <T> T withHandoffLock(UUID recipientId, Channel channel, Supplier<T> operation);
    <T> Optional<T> tryWithHandoffLock(UUID recipientId, Channel channel, Supplier<T> operation);
    void insert(ResultNoticeMail mail);
    void update(ResultNoticeMail mail);
    Optional<UUID> quizForNotice(UUID eventId, UUID recipientId);
    boolean operatorGranted(UUID operatorId, UUID quizId);
    Optional<UUID> manualActor(UUID mailId);
    void recordManualAttempt(UUID mailId, UUID actorId, Instant now);
    void recordClaim(ResultNoticeMail claim, Instant at);
    void recordHandoff(UUID claimId, Instant at);
    void recordOutcome(UUID claimId, String outcome, Instant at);
    int clearDiagnosticsBefore(Instant cutoff, int limit);
    int clearAttemptsBefore(Instant cutoff, int limit);
}
