package uk.gegc.quizmaker.features.tag.domain.repository;

import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.Scope;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface TopicRepository {
    record Creation(UUID id, Scope scope, String originalName) {
        @Override public String toString() { return "TopicCreation[redacted]"; }
    }

    Optional<Creation> creation(UUID actor, UUID command);
    /** False on a unique-key race. Reconcile the receipt in the same READ COMMITTED transaction. */
    boolean insert(UUID actor, UUID command, TopicTag tag);
    Optional<TopicTag> find(UUID id, boolean edit);
    List<TopicTag> page(Scope scope, List<String> prefixes, int offset, int limit);
    void update(TopicTag tag);
    List<TopicTag> bindings(UUID question);
    List<TopicTag> lockTags(Set<UUID> ids);
    void change(UUID question, Set<UUID> removed, Set<UUID> added);
}
