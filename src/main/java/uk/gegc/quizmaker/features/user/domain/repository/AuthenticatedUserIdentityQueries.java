package uk.gegc.quizmaker.features.user.domain.repository;

import java.util.Optional;
import java.util.UUID;

/** Scalar persisted identity reads used by the authenticated user lookup. */
public interface AuthenticatedUserIdentityQueries {
    Optional<UUID> findActiveAuthenticatedUserId(String username);

    Optional<UUID> lockActiveAuthenticatedUserId(String username);
}
