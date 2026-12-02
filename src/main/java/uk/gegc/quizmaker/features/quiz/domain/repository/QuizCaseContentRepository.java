package uk.gegc.quizmaker.features.quiz.domain.repository;

import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface QuizCaseContentRepository {
    Optional<Publication> publication(UUID revisionId);
    void insert(UUID revisionId, Publication publication, List<NewText> texts);
    Map<Binding, SavedText> read(ReadScope scope, Set<Binding> bindings);
    Set<UUID> findAvailableCaseIds(ReadScope scope, Set<UUID> caseIds);

    record Publication(UUID actorId, byte[] sourceFingerprint) { }
    record NewText(Binding binding, String passage, Kind kind, UUID documentId, Long sourceVersion) {
        @Override public String toString() { return "NewText[kind=" + kind + "]"; }
    }
    record SavedText(Snapshot snapshot, Kind kind) { }
}
