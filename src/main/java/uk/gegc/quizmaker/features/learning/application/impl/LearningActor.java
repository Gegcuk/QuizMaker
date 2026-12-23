package uk.gegc.quizmaker.features.learning.application.impl;

import org.springframework.stereotype.Component;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSessionException;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import java.util.Optional;
import java.util.UUID;

import static uk.gegc.quizmaker.features.learning.domain.model.LearningSessionException.Reason.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningSessionException.require;

/** Resolve the authenticated learner and retain active-account authority in the calling transaction. */
@Component
public class LearningActor {
    private final AuthenticatedUserLookup users;
    private final Optional<LearningRecoveryGate> recovery;

    public LearningActor(AuthenticatedUserLookup users, Optional<LearningRecoveryGate> recovery) {
        this.users = users;
        this.recovery = recovery;
    }

    UUID lock() { return resolve(true, false); }

    UUID write() { return resolve(true, true); }

    UUID find() { return resolve(false, false); }

    /** Only a committed Learning mutation can invalidate an authorized preview. */
    void changed(UUID learner) {
        recovery.ifPresent(gate -> gate.changed(learner));
    }

    private UUID resolve(boolean lock, boolean mutation) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        require(authentication instanceof UsernamePasswordAuthenticationToken && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof UserDetails, UNAUTHENTICATED);
        var principal = (UserDetails) authentication.getPrincipal();
        String name = principal.getUsername();
        require(name != null && !name.isBlank() && name.length() <= 50 && name.equals(authentication.getName())
                && principal.isEnabled() && principal.isAccountNonLocked() && principal.isAccountNonExpired()
                && principal.isCredentialsNonExpired(), UNAUTHENTICATED);
        UUID learner = (lock ? users.lockActiveUserId(name) : users.findActiveUserId(name))
                .orElseThrow(() -> new LearningSessionException(UNAVAILABLE));
        try { recovery.ifPresent(gate -> gate.enter(learner, mutation, lock)); }
        catch (RuntimeException failure) {
            throw uk.gegc.quizmaker.shared.exception.DatabaseConflictException.from(failure)
                    .<RuntimeException>map(conflict -> conflict)
                    .orElseGet(() -> new LearningSessionException(PERSISTENCE_UNAVAILABLE));
        }
        return learner;
    }
}
