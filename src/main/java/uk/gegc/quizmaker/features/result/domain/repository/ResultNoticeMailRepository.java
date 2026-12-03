package uk.gegc.quizmaker.features.result.domain.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Channel;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultNoticeMail.Outcome;

public interface ResultNoticeMailRepository {
    Optional<ResultNoticeMail> find(UUID id);
    Optional<ResultNoticeMail> latest(UUID user, Channel channel, UUID groupId);
    List<UUID> due(Instant now, int limit);
    void cancelChannel(UUID user, Channel channel, Instant at);
    Optional<Instant> enabledSince(UUID user, Channel channel);
    void setPreference(UUID user, Channel channel, Instant enabledAt);
    void lockHandoff(UUID user, Channel channel);
    Optional<Outcome> handoff(ResultNoticeMail claim, Supplier<Outcome> send);
    void insert(ResultNoticeMail mail);
    void update(ResultNoticeMail mail);
    Optional<UUID> quizForNotice(UUID eventId, UUID recipientId);
    boolean operatorGranted(UUID operatorId, UUID quizId);
    boolean attemptedManually(UUID mailId);
    void recordManualAttempt(UUID mailId, UUID actorId, Instant now);
    void recordClaim(ResultNoticeMail claim);
    void recordOutcome(UUID claimId, String outcome, Instant at);
    int clearDiagnosticsBefore(Instant cutoff, int limit);
    int clearAttemptsBefore(Instant cutoff, int limit);
}
