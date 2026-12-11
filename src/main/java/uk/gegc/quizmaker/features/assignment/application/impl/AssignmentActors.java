package uk.gegc.quizmaker.features.assignment.application.impl;

import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.UNAUTHENTICATED;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.Reason.UNAVAILABLE;
import static uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException.require;

final class AssignmentActors {
    private AssignmentActors() { }

    static UUID lockActor(AuthenticatedUserLookup users) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        require(authentication instanceof UsernamePasswordAuthenticationToken && authentication.isAuthenticated()
                && authentication.getPrincipal() instanceof UserDetails, UNAUTHENTICATED);
        var principal = (UserDetails) authentication.getPrincipal();
        require(principal.isEnabled() && principal.isAccountNonLocked() && principal.isAccountNonExpired()
                && principal.isCredentialsNonExpired() && principal.getUsername() != null
                && principal.getUsername().equals(authentication.getName()), UNAUTHENTICATED);
        return users.lockActiveUserId(principal.getUsername())
                .orElseThrow(() -> new AssignmentPublicationException(UNAVAILABLE));
    }
}
