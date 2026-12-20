package uk.gegc.quizmaker.features.attempt.domain.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.application.ScenarioInspectionService.Decision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;

public interface ScenarioInspectionRepository {
    record Graph(UUID entry, int version, int nodes, int edges, int savedNodes, int savedEdges) {}
    record Binding(UUID quiz, UUID revision, UUID assignment, UUID publication, UUID organization, UUID learner) {
        @Override public String toString() { return "ScenarioInspectionBinding[redacted]"; }
    }
    record Position(AttemptSubmissionRepository.Cause completion, boolean expiryReceipt, boolean currentAnswered) {}

    Optional<Graph> graph(UUID quiz, UUID revision);
    List<ScenarioGraph.Node> nodes(UUID revision, int offset, int limit);
    List<ScenarioGraph.Edge> edges(UUID revision, int offset, int limit);
    Optional<Binding> binding(UUID attempt);
    Position position(UUID attempt, UUID form, UUID revision, long formVersion);
    List<Decision> decisions(UUID form, int offset, int limit);
}
