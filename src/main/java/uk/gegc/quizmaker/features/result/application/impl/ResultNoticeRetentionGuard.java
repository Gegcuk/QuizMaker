package uk.gegc.quizmaker.features.result.application.impl;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRestoreControl.Window;
import uk.gegc.quizmaker.features.result.application.ResultNoticeRetentionAuthority;
import uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException;
import uk.gegc.quizmaker.features.result.domain.repository.ResultNoticeRetentionRepository;

import static uk.gegc.quizmaker.features.result.domain.model.notification.ResultEventException.Reason.UNAVAILABLE;

@Component
public class ResultNoticeRetentionGuard {
    private final ResultNoticeRetentionRepository store;
    private final Optional<ResultNoticeRestoreControl> control;
    private final Optional<ResultNoticeRetentionAuthority> authority;
    private final boolean managed;

    public ResultNoticeRetentionGuard(ResultNoticeRetentionRepository store, Optional<ResultNoticeRestoreControl> control,
            Optional<ResultNoticeRetentionAuthority> authority,
            @Value("${quizmaker.result-notices.retention-managed:false}") boolean required) {
        this.store = store;
        this.control = control;
        this.authority = authority;
        this.managed = required || control.isPresent() || authority.isPresent();
    }

    List<Window> windows(UUID recipient) {
        if (control.isEmpty()) {
            ResultEventException.require(!managed, UNAVAILABLE);
            return List.of();
        }
        var windows = List.copyOf(control.orElseThrow().lockWindows(recipient));
        ResultEventException.require(windows.stream().allMatch(w -> w.scope().recipient().equals(recipient))
                && windows.stream().map(Window::restoreId).distinct().count() == windows.size()
                && windows.stream().map(Window::scope).distinct().count() == windows.size(), UNAVAILABLE);
        return windows;
    }

    boolean complete(List<Window> windows) {
        if (windows.isEmpty()) return true;
        var checkpoints = store.checkpoints(windows.stream().map(Window::restoreId).toList());
        return windows.stream().allMatch(window -> {
            var checkpoint = checkpoints.get(window.restoreId());
            return checkpoint != null && checkpoint.binding().equals(binding(window))
                    && checkpoint.position() == window.through() && checkpoint.cancellationCommand() == null;
        });
    }

    void requireReady(UUID recipient) {
        ResultEventException.require(complete(windows(recipient)), UNAVAILABLE);
    }

    void requireDeliveryReady(UUID recipient) {
        var windows = windows(recipient);
        ResultEventException.require(complete(windows)
                && windows.stream().allMatch(window -> control.orElseThrow().deliveryReconciled(window)), UNAVAILABLE);
    }

    boolean available(UUID recipient, UUID eventId) {
        requireReady(recipient);
        return visible(recipient, eventId);
    }

    boolean deliveryAvailable(UUID recipient, UUID eventId) {
        requireDeliveryReady(recipient);
        return visible(recipient, eventId);
    }

    private boolean visible(UUID recipient, UUID eventId) {
        if (managed) {
            ResultEventException.require(authority.isPresent()
                    && authority.orElseThrow().displayAllowed(recipient, eventId), UNAVAILABLE);
        }
        return !suppressed(recipient, eventId);
    }

    boolean suppressed(UUID recipient, UUID eventId) {
        return store.suppressed(recipient, eventId);
    }

    void requireUnmanagedCleanup() {
        ResultEventException.require(!managed, UNAVAILABLE);
    }

    static String binding(Window window) {
        var scope = window.scope();
        return String.join("/", window.snapshotId().toString(), window.lineageId().toString(),
                window.evidenceId().toString(), scope.installation().toString(), String.valueOf(scope.organization()),
                scope.recipient().toString(), Long.toString(window.after()), Long.toString(window.through()));
    }
}
