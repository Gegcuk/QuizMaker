package uk.gegc.quizmaker.features.quiz.application.impl;

import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Draft;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;

import java.util.Collection;
import java.util.HashSet;
import java.util.UUID;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.require;

final class QuizPublicationAccess {
    private QuizPublicationAccess() { }

    static String principal() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        require(authentication != null && authentication.isAuthenticated()
                && !new AuthenticationTrustResolverImpl().isAnonymous(authentication), UNAUTHENTICATED);
        return authentication.getName();
    }

    static Draft authorized(QuizPublicationRepository repository, Actor actor, UUID quizId, boolean publishing) {
        require(quizId != null, INVALID_INPUT);
        require(actor.elevated() || actor.permissions().contains("QUIZ_UPDATE"), UNAVAILABLE);
        var draft = repository.draft(quizId, publishing).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        require(actor.elevated() || actor.id().equals(draft.ownerId()), UNAVAILABLE);
        require(!publishing || !"PUBLIC".equals(draft.visibility()) || actor.elevated(), UNAVAILABLE);
        return draft;
    }

    static void requireQuestionSources(QuestionSourceScopeRepository repository, Actor actor, Collection<UUID> ids) {
        var sources = repository.lockSources(ids);
        require(sources.stream().map(QuestionSourceScopeRepository.SourceScope::questionId).collect(Collectors.toSet())
                .equals(new HashSet<>(ids))
                && sources.stream().allMatch(source -> source.ownerId() != null)
                && (actor.elevated() || actor.permissions().contains("QUESTION_ADMIN")
                || sources.stream().allMatch(source -> source.ownedBy(actor.id()))), UNAVAILABLE);
    }
}
