package uk.gegc.quizmaker.features.recording.application;

import uk.gegc.quizmaker.features.recording.application.RecordingStateReader.Scope;

import java.util.Optional;
import java.util.UUID;

/** Resolve the current installation and any organization membership on the server.
 * Hold the account's visibility and scope through the caller's transaction. Empty denies access.
 */
@FunctionalInterface
public interface RecordingScopeAuthority {
    Optional<Scope> lockCurrent(UUID authenticatedOwner);
}
