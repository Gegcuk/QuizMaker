package uk.gegc.quizmaker.features.quiz.revision;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import uk.gegc.quizmaker.features.live.application.LiveRetentionControl;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService.*;

/** The installation journal lives outside the database being restored. */
final class LiveRetentionFixture implements LiveRetentionControl {
    final UUID installation = UUID.randomUUID();
    final UUID actor = UUID.randomUUID();
    final Map<UUID, Decision> decisions = new HashMap<>();
    int version = 1;
    Window window;
    List<Change> history = List.of();
    boolean authorized = true;
    boolean covered;
    BooleanSupplier verifySurvivors;
    boolean offline;

    void reset() {
        window = null;
        decisions.clear();
        history = List.of();
        version = 1;
        covered = offline = false;
        verifySurvivors = () -> true;
        authorized = true;
    }

    Scope scope(UUID session) { return new Scope(installation, null, session); }

    void restore(UUID session, List<Change> evidence) {
        history = List.copyOf(evidence);
        window = new Window(scope(session), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), history.size());
    }

    @Override public State lock(UUID session, boolean exclusive) {
        if (offline) throw new IllegalStateException("private adapter failure");
        return new State(scope(session), Optional.ofNullable(window).filter(w -> session.equals(w.scope().sessionId())));
    }

    @Override public Grant authorize(Scope scope, Operation operation) {
        return authorized && scope.equals(scope(scope.sessionId()))
                ? new Grant(actor, version, Instant.parse("2100-01-01T00:00:00Z")) : null;
    }

    @Override public Map<UUID, Decision> decisions(Scope scope, List<Source> sources) {
        var result = new HashMap<UUID, Decision>();
        for (var source : sources) {
            if (source.kind() == Kind.EVENT) result.put(source.id(), new Decision(1, Purpose.RAW, Protection.CLEAR, null));
            if (decisions.containsKey(source.id())) result.put(source.id(), decisions.get(source.id()));
        }
        return result;
    }

    @Override public Step step(Window requested, long position) {
        return new Step(window, position, history.get(Math.toIntExact(position - 1)), true);
    }
    @Override public boolean verifyRemaining(Window requested) {
        return covered && requested.equals(window) && verifySurvivors.getAsBoolean();
    }
}
