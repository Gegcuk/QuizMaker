package uk.gegc.quizmaker.features.question.application.impl;

import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import uk.gegc.quizmaker.features.question.application.QuestionBulkDeleteService;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkDeleteRepository;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkDeleteRepository.Membership;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;
import uk.gegc.quizmaker.shared.exception.ValidationException;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

@Service
public class QuestionBulkDeleteServiceImpl implements QuestionBulkDeleteService {
    private static final AuthenticationTrustResolverImpl TRUST = new AuthenticationTrustResolverImpl();
    private final QuestionBulkDeleteRepository questions;
    private final QuizPublicationRepository authors;
    private final AuthenticatedUserLookup users;
    private final TransactionTemplate transaction;

    public QuestionBulkDeleteServiceImpl(QuestionBulkDeleteRepository questions, QuizPublicationRepository authors,
                                         AuthenticatedUserLookup users, PlatformTransactionManager transactionManager) {
        this.questions = questions;
        this.authors = authors;
        this.users = users;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public int delete(List<UUID> questionIds) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || TRUST.isAnonymous(authentication)) {
            throw new UnauthorizedException("Authentication required");
        }
        if (questionIds == null || questionIds.isEmpty() || questionIds.size() > MAX_QUESTIONS
                || questionIds.stream().anyMatch(Objects::isNull)
                || new HashSet<>(questionIds).size() != questionIds.size()) {
            throw new ValidationException("Supply between 1 and 50 unique question IDs");
        }

        var ids = List.copyOf(questionIds);
        try {
            return transaction.execute(status -> deleteBatch(authentication.getName(), ids));
        } catch (DataAccessException | TransactionException failure) {
            if (failure instanceof ConcurrencyFailureException || DatabaseConflictException.from(failure).isPresent()) {
                throw changed();
            }
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "Question deletion is temporarily unavailable");
        }
    }

    private int deleteBatch(String principal, List<UUID> ids) {
        UUID owner = users.lockActiveUserId(principal)
                .filter(id -> authors.actorById(id)
                        .filter(actor -> actor.permissions().contains(PermissionName.QUESTION_DELETE.name())).isPresent())
                .orElseThrow(() -> new ForbiddenException("QUESTION_DELETE is required"));

        requireOwned(ids, owner, false);
        var memberships = questions.memberships(ids);
        var quizIds = memberships.stream().map(Membership::quizId).distinct().toList();
        // Lock quizzes before questions, as publication does. The quiz row also excludes
        // concurrent legacy attempt inserts through the attempts-to-quizzes foreign key.
        var quizzes = questions.lockQuizzes(quizIds);
        requireOwned(ids, owner, true);
        // The question lock excludes new associations via their foreign key. Recheck after
        // acquiring it to catch associations that committed while the locks were being taken.
        if (!memberships.equals(questions.memberships(ids))) throw changed();
        if (quizzes.size() != quizIds.size() || quizzes.stream().anyMatch(quiz -> !owner.equals(quiz.ownerId()))) {
            throw unavailableQuestion();
        }
        if (quizzes.stream().anyMatch(quiz -> !quiz.editableDraft())
                || questions.hasQuizHistory(quizIds) || questions.hasQuestionHistory(ids)) {
            throw new ResponseStatusException(CONFLICT, "One or more questions are protected from bulk deletion");
        }

        int deleted = questions.markDeleted(ids);
        if (deleted != ids.size()) throw changed();
        return deleted;
    }

    private void requireOwned(List<UUID> ids, UUID owner, boolean lock) {
        if (questions.ownedQuestions(ids, owner, lock).size() != ids.size()) throw unavailableQuestion();
    }

    private static ResourceNotFoundException unavailableQuestion() {
        return new ResourceNotFoundException("One or more questions are unavailable");
    }

    private static ResponseStatusException changed() {
        return new ResponseStatusException(CONFLICT, "Questions changed during bulk deletion");
    }
}
