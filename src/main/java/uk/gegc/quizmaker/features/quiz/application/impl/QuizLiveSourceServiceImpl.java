package uk.gegc.quizmaker.features.quiz.application.impl;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.live.application.LiveResponseService;
import uk.gegc.quizmaker.features.question.application.PublishedQuestionContractService;
import uk.gegc.quizmaker.features.quiz.application.QuizLiveSourceService;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPracticeSourceRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository.BoundQuestion;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class QuizLiveSourceServiceImpl implements QuizLiveSourceService {
    private final AuthenticatedUserLookup users;
    private final QuizPracticeSourceRepository source;
    private final QuizRevisionRepository revisions;
    private final PublishedQuestionContractService contracts;
    private final boolean responsesEnabled;

    public QuizLiveSourceServiceImpl(AuthenticatedUserLookup users, QuizPracticeSourceRepository source,
                                     QuizRevisionRepository revisions, PublishedQuestionContractService contracts,
                                     @Value("${" + LiveResponseService.HTTP_ENABLED + ":false}") boolean responsesEnabled) {
        this.users = users;
        this.source = source;
        this.revisions = revisions;
        this.contracts = contracts;
        this.responsesEnabled = responsesEnabled;
    }

    @Override
    public Optional<UUID> lockHost(UUID quizId) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof UsernamePasswordAuthenticationToken token) || !token.isAuthenticated()
                || !(token.getPrincipal() instanceof UserDetails principal)
                || !principal.isEnabled() || !principal.isAccountNonLocked()
                || !principal.isAccountNonExpired() || !principal.isCredentialsNonExpired()
                || principal.getUsername() == null || !principal.getUsername().equals(token.getName())) {
            return Optional.empty();
        }
        return users.lockActiveUserId(principal.getUsername())
                .filter(actor -> source.lockPermissions(actor).contains(PermissionName.QUIZ_UPDATE.name()))
                .filter(actor -> source.lockQuiz(quizId).filter(quiz -> actor.equals(quiz.ownerId())).isPresent());
    }

    @Override
    public boolean hasPublishedFlatContent(UUID quizId, UUID revisionId) {
        return source.hasPublishedFlatContent(quizId, revisionId);
    }

    @Override
    public void prepareResponseContracts(UUID quizId, UUID revisionId) {
        if (responsesEnabled) contracts.bind(quizId, revisionId);
    }

    @Override
    public Optional<BoundQuestion> responseQuestion(UUID revisionId, UUID itemId) {
        return revisions.findLiveResponseQuestion(revisionId, itemId);
    }

    @Override
    public Optional<Item> nextItem(UUID quizId, UUID revisionId, int afterPosition) {
        return source.nextPublishedFlatItem(quizId, revisionId, afterPosition)
                .map(item -> new Item(item.id(), item.position()));
    }
}
