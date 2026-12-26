package uk.gegc.quizmaker.features.assignment.application.impl;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentContract.Definition;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.repository.AssignmentPublicationRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

/** Runs inside the authorized D38 assignment publication, before any learner can start it. */
@Component
@ConditionalOnProperty(name = "quizmaker.attempts.formal-exam-flow-enabled", havingValue = "true")
public final class FormalAssignmentQuestionBinding {
    private final AssignmentPublicationRepository publications;
    private final QuizRevisionRepository revisions;
    private final QuestionRevisionContractService contracts;
    private final QuestionContractRegistry registry;

    FormalAssignmentQuestionBinding(AssignmentPublicationRepository publications, QuizRevisionRepository revisions,
            QuestionRevisionContractService contracts, QuestionContractRegistry registry) {
        this.publications = publications;
        this.revisions = revisions;
        this.contracts = contracts;
        this.registry = registry;
    }

    void bind(Definition definition) {
        var exam = definition.policy().formalExam();
        if (exam == null || !exam.supportsParticipantStart()) return;
        var source = publications.formalSource(definition.quizRevisionId()).orElseThrow(FormalAssignmentQuestionBinding::invalidBank);
        var revision = revisions.findById(source.contentOwnerId(), definition.quizRevisionId())
                .orElseThrow(FormalAssignmentQuestionBinding::invalidBank);
        var bindings = new LinkedHashMap<UUID, QuestionContractBinding>();
        for (var item : revision.items()) {
            var question = item.question();
            var binding = SupportedQuestionContracts.binding(question);
            registry.resolve(binding).response().optionLayout(question);
            bindings.putIfAbsent(question.id(), binding);
        }
        contracts.bindPublication(revision.ownerId(), revision.id(), List.copyOf(bindings.values()));
    }

    private static AssignmentPublicationException invalidBank() {
        return new AssignmentPublicationException(AssignmentPublicationException.FormalFinding.INVALID_EXAM_BANK);
    }
}
