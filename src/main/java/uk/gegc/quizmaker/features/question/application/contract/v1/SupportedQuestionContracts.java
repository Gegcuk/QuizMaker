package uk.gegc.quizmaker.features.question.application.contract.v1;

import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.contract.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;

/** Exact delivered family versions; the five-family #701 catalogue remains frozen. */
public final class SupportedQuestionContracts {
    public static final ContractVersion OPEN_RESPONSE = new ContractVersion("question.open.response", 1);
    public static final ContractVersion OPEN_SCORING = new ContractVersion("question.open.binary", 1);
    public static final ContractVersion MATCHING_RESPONSE = new ContractVersion("question.matching.response", 1);
    public static final ContractVersion MATCHING_SCORING = new ContractVersion("question.matching.binary", 1);
    public static final ContractVersion COMPLIANCE_RESPONSE = new ContractVersion("question.compliance.response", 1);
    public static final ContractVersion COMPLIANCE_SCORING = new ContractVersion("question.compliance.binary", 1);
    public static final ContractVersion HOTSPOT_RESPONSE = new ContractVersion("question.hotspot.response", 1);
    public static final ContractVersion HOTSPOT_SCORING = new ContractVersion("question.hotspot.binary", 1);

    private SupportedQuestionContracts() { }

    public static ContractVersion response(QuestionType type) {
        if (type == QuestionType.OPEN) return OPEN_RESPONSE;
        if (type == QuestionType.COMPLIANCE) return COMPLIANCE_RESPONSE;
        if (type == QuestionType.HOTSPOT) return HOTSPOT_RESPONSE;
        return type == QuestionType.MATCHING ? MATCHING_RESPONSE : BaselineQuestionContracts.response(type);
    }

    public static ContractVersion scoring(QuestionType type) {
        if (type == QuestionType.OPEN) return OPEN_SCORING;
        if (type == QuestionType.COMPLIANCE) return COMPLIANCE_SCORING;
        if (type == QuestionType.HOTSPOT) return HOTSPOT_SCORING;
        return type == QuestionType.MATCHING ? MATCHING_SCORING : BaselineQuestionContracts.scoring(type);
    }

    public static QuestionContractBinding binding(QuestionRevision question) {
        if (question == null) throw new ContractResolutionException(ContractResolutionException.Reason.INVALID_BINDING);
        if (question.routingChoice()) return new QuestionContractBinding(question.id(), ScenarioChoiceContract.VERSION, ScenarioChoiceContract.VERSION);
        return new QuestionContractBinding(question.id(), response(question.type()), scoring(question.type()));
    }
}
