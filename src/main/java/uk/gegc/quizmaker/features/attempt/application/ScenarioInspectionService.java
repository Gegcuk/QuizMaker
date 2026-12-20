package uk.gegc.quizmaker.features.attempt.application;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidator.StoredRule;

public interface ScenarioInspectionService {
    int MAX_PAGE_SIZE = 100;

    GraphPage graph(UUID quiz, UUID revision, int offset, int limit);
    HistoryPage history(UUID attempt, int offset, Integer through, int limit);

    record GraphPage(UUID revisionId, int graphVersion, UUID entryNodeId, int nodeCount, int edgeCount,
                     List<ScenarioGraph.Node> nodes, List<Edge> edges, Integer nextOffset) {
        @Override public String toString() { return "ScenarioGraphPage[redacted]"; }
    }

    record Edge(UUID id, UUID from, UUID to, int position, ScenarioGraph.EdgeType type, StoredRule rule) {
        @Override public String toString() { return "ScenarioInspectionEdge[redacted]"; }
    }

    enum Progress { IN_PROGRESS, WAITING_FOR_ANSWER, TERMINAL_READY, SUBMITTED, EXPIRED, CANCELLED }
    enum Failure { INVALID_PAGE, NOT_FOUND, EVIDENCE_UNAVAILABLE, TEMPORARILY_UNAVAILABLE }

    record HistoryPage(UUID quizId, UUID revisionId, int graphVersion, UUID assignmentPublicationId,
                       Progress progress, long stateVersion, long formVersion, int through, List<Decision> decisions,
                       @Schema(types = {"integer", "null"}, format = "int32") Integer nextOffset) {
        @Override public String toString() { return "ScenarioHistoryPage[redacted]"; }
    }

    record Decision(long stateVersionBefore, int formVersionBefore,
                    @Schema(types = {"string", "null"}, format = "uuid") UUID fromNodeId, UUID toNodeId,
                    @Schema(types = {"string", "null"}, format = "uuid") UUID deliveredItemId,
                    List<Transition> transitions, List<EvidenceRef> evidence) {
        @Override public String toString() { return "ScenarioInspectionDecision[redacted]"; }
    }

    record Transition(UUID edgeId, ScenarioGraph.EdgeType type,
                      @Schema(types = {"integer", "null"}, format = "int32") Integer conditionVersion) {
        @Override public String toString() { return "ScenarioInspectionTransition[redacted]"; }
    }

    record EvidenceRef(UUID formItemId, UUID acceptedResponseId) {
        @Override public String toString() { return "ScenarioInspectionEvidence[redacted]"; }
    }

    final class InspectionException extends RuntimeException {
        private final Failure failure;

        public InspectionException(Failure failure) {
            super(failure.name());
            this.failure = failure;
        }

        public Failure failure() { return failure; }

        public static void require(boolean condition, Failure failure) {
            if (!condition) throw new InspectionException(failure);
        }
    }
}
