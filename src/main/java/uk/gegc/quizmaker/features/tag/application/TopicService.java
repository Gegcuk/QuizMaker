package uk.gegc.quizmaker.features.tag.application;

import uk.gegc.quizmaker.features.tag.domain.model.TopicTag;
import uk.gegc.quizmaker.features.tag.domain.model.TopicTag.Kind;

import java.util.List;
import java.util.UUID;

public interface TopicService {
    UUID create(Kind kind, UUID scopeId, String name, UUID commandId);
    TopicTag read(UUID id);
    List<TopicTag> list(Kind kind, UUID scopeId, String prefix, int page, int size);
    TopicTag rename(UUID id, long expectedVersion, String name);
    TopicTag retire(UUID id, long expectedVersion);
    List<TopicTag> bindings(UUID questionId);
    List<TopicTag> replace(UUID questionId, List<UUID> expected, List<UUID> topics);
}
