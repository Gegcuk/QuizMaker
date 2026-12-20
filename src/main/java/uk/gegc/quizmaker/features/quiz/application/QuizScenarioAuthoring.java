package uk.gegc.quizmaker.features.quiz.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.annotation.JsonInclude;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioPredicate;

import java.util.List;
import java.util.UUID;

public interface QuizScenarioAuthoring {
    record Publication(int version, UUID baseRevisionId, long expectedPublicationVersion, UUID commandId,
                       UUID entryNodeId, List<Node> nodes, List<Edge> edges) {
        @Override public String toString() { return "ScenarioPublication[redacted]"; }
    }

    record Node(UUID id, ScenarioGraph.NodeType type, UUID questionRevisionId,
                @JsonInclude(JsonInclude.Include.NON_NULL) RoutingChoice routingChoice) {
        public Node(UUID id, ScenarioGraph.NodeType type, UUID questionRevisionId) { this(id, type, questionRevisionId, null); }
    }

    record RoutingChoice(String prompt, List<ParticipantContent.Option> options) {
        @Override public String toString() { return "ScenarioRoutingChoice[redacted]"; }
    }

    enum Score { FULL_CREDIT, NOT_FULL_CREDIT }

    record Condition(int version, Score score, Integer priority,
                     @JsonInclude(JsonInclude.Include.NON_NULL) ScenarioPredicate predicate) {
        public Condition(int version, Score score, Integer priority) { this(version, score, priority, null); }
    }

    /** An edge with no condition is the explicitly authored default. */
    record Edge(UUID id, UUID from, UUID to, Condition condition) {}

    record Published(UUID quizId, UUID revisionId, int revisionSchemaVersion, boolean replayed) {}

    record Step(UUID nodeId, QuestionType type, JsonNode response) {
        @Override public String toString() { return "ScenarioPreviewStep[redacted]"; }
    }

    record Item(UUID nodeId, QuestionType type, String questionText, ParticipantContent content) {
        @Override public String toString() { return "ScenarioPreviewItem[redacted]"; }
    }

    record Preview(UUID revisionId, List<UUID> path, boolean terminal, Item currentItem) {
        @Override public String toString() { return "ScenarioPreview[redacted]"; }
    }

    Published publish(UUID quizId, Publication command);

    Preview preview(UUID quizId, UUID revisionId, List<Step> steps);
}
