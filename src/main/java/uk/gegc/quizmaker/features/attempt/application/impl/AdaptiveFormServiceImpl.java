package uk.gegc.quizmaker.features.attempt.application.impl;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.attempt.application.AdaptiveFormService;
import uk.gegc.quizmaker.features.attempt.application.transaction.AttemptTransactions;
import uk.gegc.quizmaker.features.attempt.domain.repository.AdaptiveFormRepository;
import uk.gegc.quizmaker.features.question.application.QuestionRevisionContractService;
import uk.gegc.quizmaker.features.question.application.contract.v1.SupportedQuestionContracts;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.AdaptiveCoverage;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.repository.AdaptiveConfigurationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class AdaptiveFormServiceImpl implements AdaptiveFormService {
    private final PlatformTransactionManager transactions;
    private final AdaptiveFormRepository forms;
    private final AdaptiveConfigurationRepository configurations;
    private final QuizPublicationRepository publications;
    private final QuizRevisionRepository revisions;
    private final QuestionRevisionContractService contracts;

    public AdaptiveFormServiceImpl(PlatformTransactionManager transactions, AdaptiveFormRepository forms,
            AdaptiveConfigurationRepository configurations, QuizPublicationRepository publications,
            QuizRevisionRepository revisions, QuestionRevisionContractService contracts) {
        this.transactions = transactions;
        this.forms = forms;
        this.configurations = configurations;
        this.publications = publications;
        this.revisions = revisions;
        this.contracts = contracts;
    }

    @Override public Binding create(UUID quizId, UUID revisionId, long publicationVersion, UUID configurationId,
                                    UUID newFormId, Eligibility eligibility) {
        AttemptTransactions.requireCompatible(transactions, true);
        require(quizId != null && revisionId != null && publicationVersion > 0 && configurationId != null
                && newFormId != null && eligibility != null, INVALID_INPUT);
        var owner = publications.draft(quizId, false).orElseThrow(() -> new PublicationException(UNAVAILABLE)).ownerId();
        require(publications.current(quizId).filter(p -> p.version() == publicationVersion
                && p.revision().id().equals(revisionId)).isPresent(), STALE_PUBLICATION);
        var binding = exact(quizId, revisionId, configurationId);
        contracts.declareScope(owner, Set.of(revisionId));
        var revision = revisions.findByIdForShare(owner, revisionId).filter(r -> r.quizId().equals(quizId))
                .orElseThrow(() -> new PublicationException(INVALID_RETAINED_REVISION));
        var resolved = contracts.resolve(owner, revisionId);
        for (var item : revision.items()) {
            var actual = resolved.get(item.question().id());
            require(actual != null && actual.binding().equals(SupportedQuestionContracts.binding(item.question())),
                    INVALID_RETAINED_REVISION);
        }
        Set<UUID> excluded;
        try { excluded = Set.copyOf(eligibility.lockExcludedQuestionRevisions(revisionId)); }
        catch (PublicationException denial) { throw denial; }
        catch (RuntimeException unavailable) { throw new PublicationException(PERSISTENCE_UNAVAILABLE); }
        AdaptiveCoverage.evaluate(revision, binding.configuration(), excluded).requireSufficient();
        forms.create(newFormId, revisionId, configurationId, excluded);
        return binding;
    }

    @Override public Optional<Binding> read(UUID quizId, UUID revisionId, UUID formId) {
        AttemptTransactions.requireCompatible(transactions, false);
        require(quizId != null && revisionId != null && formId != null, INVALID_INPUT);
        return forms.configuration(quizId, formId, revisionId).map(id -> exact(quizId, revisionId, id));
    }

    private Binding exact(UUID quizId, UUID revisionId, UUID id) {
        var saved = configurations.read(quizId, id).filter(c -> c.revisionId().equals(revisionId))
                .orElseThrow(() -> new PublicationException(INVALID_RETAINED_REVISION));
        return new Binding(id, revisionId, saved.configuration());
    }
}
