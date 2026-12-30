package uk.gegc.quizmaker.features.live.application.impl;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.live.application.LiveRecoveryAccess;
import uk.gegc.quizmaker.features.live.application.LiveRetentionControl;
import uk.gegc.quizmaker.features.live.application.LiveRetentionControl.*;
import uk.gegc.quizmaker.features.live.application.LiveRetentionService.Failure;
import uk.gegc.quizmaker.features.live.domain.repository.LiveRetentionRepository;

import static uk.gegc.quizmaker.features.live.application.LiveRetentionService.Failure.Reason.UNAVAILABLE;

@Component
public class LiveRecoveryGuard implements LiveRecoveryAccess {
    private final LiveRetentionRepository store;
    private final LiveRetentionControl control;
    private final boolean managed;

    public LiveRecoveryGuard(LiveRetentionRepository store, List<LiveRetentionControl> controls,
                             @Value("${quizmaker.live.retention-managed:false}") boolean required) {
        this.store = store;
        managed = required;
        control = required && controls.size() == 1 ? controls.get(0) : null;
    }

    @Override public boolean available(UUID session) {
        if (!managed) return true;
        try {
            return ready(state(session, false));
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    boolean configured() { return control != null; }

    LiveRetentionControl control() {
        if (control == null) throw new Failure(UNAVAILABLE);
        return control;
    }

    State state(UUID session, boolean exclusive) {
        var state = control().lock(session, exclusive);
        if (state == null || state.scope() == null || state.scope().installationId() == null
                || !session.equals(state.scope().sessionId()) || state.window() == null) throw new Failure(UNAVAILABLE);
        state.window().ifPresent(w -> {
            if (!state.scope().equals(w.scope()) || w.restoreId() == null || w.snapshotId() == null
                    || w.lineageId() == null || w.evidenceId() == null || w.steps() < 0) throw new Failure(UNAVAILABLE);
        });
        return state;
    }

    boolean ready(State state) {
        return state.window().map(w -> store.progress(w.scope().sessionId(), w.restoreId())
                .filter(p -> p.verified() && p.position() == w.steps() && p.binding().equals(binding(w)))
                .isPresent()).orElse(true);
    }

    static String binding(Window w) {
        return String.join("/", w.scope().installationId().toString(), String.valueOf(w.scope().organizationId()),
                w.snapshotId().toString(), w.lineageId().toString(), w.evidenceId().toString(), Long.toString(w.steps()));
    }
}
