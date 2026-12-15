package uk.gegc.quizmaker.features.user.domain.repository;

import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

import java.util.Optional;
import java.util.UUID;

/** Scalar persisted identity reads used by the authenticated user lookup. */
public interface AuthenticatedUserIdentityQueries {
    Optional<UUID> findActiveAuthenticatedUserId(String username);

    Optional<UUID> lockActiveAuthenticatedUserId(String username);

    boolean lockActiveRecordingOwner(UUID storedOwner);

    /** After locking the active account, retain one current grant path until the caller completes. */
    boolean lockPermissionGrant(UUID userId, PermissionName permission);
}
