package uk.gegc.quizmaker.features.attempt.application.impl;

import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl;
import uk.gegc.quizmaker.features.attempt.application.GuestRestoreControl.Window;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionAuthority;
import uk.gegc.quizmaker.features.attempt.application.GuestRetentionService.Scope;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccess.Resource;
import uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException;
import uk.gegc.quizmaker.features.attempt.domain.model.subject.GuestAttemptSubject;
import uk.gegc.quizmaker.features.attempt.domain.repository.GuestRetentionRepository;

import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.attempt.domain.model.guest.GuestAccessException.require;

@Component
public class GuestRecoveryGuard {
    private final GuestRetentionRepository store;
    private final GuestRestoreControl control;
    private final boolean managed;

    public GuestRecoveryGuard(GuestRetentionRepository store, List<GuestRestoreControl> controls,
                              List<GuestRetentionAuthority> authorities,
                              @Value("${quizmaker.attempts.guest-retention-managed:false}") boolean required,
                              @Value("${quizmaker.attempts.guest-exchange-enabled:false}") boolean exchangeEnabled) {
        this.store = store;
        managed = required || exchangeEnabled || !controls.isEmpty() || !authorities.isEmpty();
        control = controls.size() == 1 && authorities.size() == 1 ? controls.get(0) : null;
    }

    public void requireReady(Resource resource) {
        if (!managed) return;
        try {
            state(resource, false).window().ifPresent(this::verified);
        } catch (RuntimeException failure) {
            throw new GuestAccessException(UNAVAILABLE);
        }
    }

    void requireCurrent(GuestAttemptSubject guest) {
        if (!managed) return;
        requireReady(guest.resource());
        // The initial lookup only locates the publication. A cleanup may have won before the scope lock.
        require(store.current(guest), UNAVAILABLE);
    }

    Optional<Window> maintenance(Scope scope, boolean replay) {
        var state = state(scope.resource(), true);
        require(state.scope().equals(scope), UNAVAILABLE);
        if (!replay) state.window().ifPresent(this::verified);
        return state.window();
    }

    private GuestRestoreControl.State state(Resource resource, boolean exclusive) {
        require(control != null, UNAVAILABLE);
        var state = control.lock(resource, exclusive);
        require(state != null && state.scope() != null && state.scope().installationId() != null
                && resource.equals(state.scope().resource()) && state.window() != null, UNAVAILABLE);
        state.window().ifPresent(w -> require(state.scope().equals(w.scope()) && w.restoreId() != null
                && w.snapshotId() != null && w.evidenceId() != null && w.lineageId() != null && w.steps() >= 0, UNAVAILABLE));
        return state;
    }

    static String binding(Window window) {
        return String.join("/", window.scope().installationId().toString(), String.valueOf(window.scope().organizationId()),
                window.snapshotId().toString(), window.lineageId().toString(), window.evidenceId().toString(),
                Long.toString(window.steps()));
    }

    private void verified(Window window) {
        require(store.checkpoint(window.scope().resource(), window.restoreId()).filter(c -> c.verified()
                && c.position() == window.steps() && c.binding().equals(binding(window))).isPresent(), UNAVAILABLE);
    }
}
