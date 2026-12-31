package uk.gegc.quizmaker.features.tag.application;

import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.Action;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.Scope;

import java.util.Set;
import java.util.UUID;

/** Installation adapter. Verify current membership and exact use or catalogue-management
 * grants in bulk, protecting them until the caller's transaction completes. */
public interface TopicScopeAuthority {
    boolean allows(UUID actor, Set<Scope> sharedScopes, Action action);
}
