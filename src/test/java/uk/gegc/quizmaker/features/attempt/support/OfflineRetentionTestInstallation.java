package uk.gegc.quizmaker.features.attempt.support;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongFunction;
import uk.gegc.quizmaker.features.attempt.application.OfflineRestoreControl;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionAuthority;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Scope;
import uk.gegc.quizmaker.features.attempt.application.OfflineRetentionService.Target;
import uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException;

import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.DENIED;
import static uk.gegc.quizmaker.features.attempt.application.offline.OfflineContractException.Reason.UNAVAILABLE;

public final class OfflineRetentionTestInstallation implements OfflineRetentionAuthority, OfflineRestoreControl {
    public final UUID id = UUID.randomUUID();
    public UUID actor = UUID.randomUUID();
    public final Set<Scope> allowed = ConcurrentHashMap.newKeySet();
    public final Set<UUID> unavailable = ConcurrentHashMap.newKeySet();
    public final Map<UUID, Protection> protections = new ConcurrentHashMap<>();
    public final Map<UUID, Window> windows = new ConcurrentHashMap<>();
    public LongFunction<Entry> readEntry = position -> { throw new OfflineContractException(UNAVAILABLE); };
    public LongFunction<Sequence> readSequence = position -> { throw new OfflineContractException(UNAVAILABLE); };
    public LongFunction<SecurityEvidence> readSecurity = position -> { throw new OfflineContractException(UNAVAILABLE); };

    public Scope allow(UUID attempt, UUID subject) {
        var scope = new Scope(id, attempt, subject);
        allowed.add(scope);
        return scope;
    }

    @Override
    public void requireScope(Scope scope, Operation operation) {
        if (!allowed.contains(scope)) throw new OfflineContractException(DENIED);
    }

    @Override
    public Grant lock(Scope scope, Operation operation, Target target) {
        requireScope(scope, operation);
        return new Grant(actor, 1, protection(scope.attemptId()), Instant.parse("2035-01-01T00:00:00Z"));
    }

    @Override
    public boolean participantAccessAllowed(UUID attemptId, UUID subjectId) {
        return allowed.contains(new Scope(id, attemptId, subjectId))
                && switch (protection(attemptId)) {
                    case CLEAR, SCHEDULING_HOLD -> true;
                    default -> false;
                };
    }

    @Override
    public Optional<Window> lockWindow(UUID attemptId, UUID subjectId) {
        if (unavailable.contains(attemptId)) throw new OfflineContractException(UNAVAILABLE);
        return Optional.ofNullable(windows.get(attemptId));
    }

    @Override
    public Entry entry(Window window, long position) {
        if (!window.equals(windows.get(window.scope().attemptId()))) throw new OfflineContractException(UNAVAILABLE);
        return readEntry.apply(position);
    }

    @Override
    public Sequence sequence(Window window, long sequence) {
        if (!window.equals(windows.get(window.scope().attemptId()))) throw new OfflineContractException(UNAVAILABLE);
        return readSequence.apply(sequence);
    }

    @Override
    public SecurityEvidence securityEvent(Window window, long position) {
        if (!window.equals(windows.get(window.scope().attemptId()))) throw new OfflineContractException(UNAVAILABLE);
        return readSecurity.apply(position);
    }

    private Protection protection(UUID attempt) {
        return protections.getOrDefault(attempt, Protection.CLEAR);
    }
}
