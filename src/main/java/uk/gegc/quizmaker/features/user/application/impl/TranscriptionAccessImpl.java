package uk.gegc.quizmaker.features.user.application.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.application.TranscriptionAccess;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class TranscriptionAccessImpl implements TranscriptionAccess {
    private final AuthenticatedUserLookup users;
    private final UserRepository grants;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireWorkerGrant(UUID storedOwner) {
        try {
            grants.flush();
            if (storedOwner == null || !grants.lockActiveRecordingOwner(storedOwner)
                    || !grants.lockPermissionGrant(storedOwner, PermissionName.TRANSCRIPTION_CREATE)) {
                throw new ForbiddenException("Transcription permission required");
            }
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Reader requireReader() {
        UUID actor = requireCreator();
        return new Reader(actor, grants.lockPermissionGrant(actor, PermissionName.QUIZ_CREATE));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requireCreator() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof UsernamePasswordAuthenticationToken) || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UserDetails principal)
                || !principal.isEnabled() || !principal.isAccountNonLocked()
                || !principal.isAccountNonExpired() || !principal.isCredentialsNonExpired()
                || principal.getUsername() == null || !principal.getUsername().equals(authentication.getName())) {
            log.debug("Transcription access outcome=unauthenticated");
            throw new UnauthorizedException("Authentication required");
        }

        try {
            // Both locking reads use JDBC. Flush the caller's pending JPA changes before either read.
            grants.flush();
            var actor = users.lockActiveUserId(principal.getUsername());
            // Session authorities can be stale and include role names in the same namespace.
            if (actor.isEmpty() || !grants.lockPermissionGrant(actor.get(), PermissionName.TRANSCRIPTION_CREATE)) {
                log.debug("Transcription access outcome=denied");
                throw new ForbiddenException("Transcription permission required");
            }
            log.debug("Transcription access outcome=permitted");
            return actor.get();
        } catch (DataAccessException failure) {
            log.debug("Transcription access outcome=unavailable");
            throw SafeDataAccess.sanitize(failure);
        }
    }
}
