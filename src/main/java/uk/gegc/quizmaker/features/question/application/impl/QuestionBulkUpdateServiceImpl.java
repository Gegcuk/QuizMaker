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
import uk.gegc.quizmaker.features.question.application.QuestionBulkUpdateService;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionBulkUpdateRepository;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.user.application.AuthenticatedUserLookup;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.exception.UnauthorizedException;
import uk.gegc.quizmaker.shared.exception.ValidationException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE;

@Service
public class QuestionBulkUpdateServiceImpl implements QuestionBulkUpdateService {
    private static final AuthenticationTrustResolverImpl TRUST = new AuthenticationTrustResolverImpl();
    private final QuestionBulkUpdateRepository questions;
    private final QuizPublicationRepository authors;
    private final AuthenticatedUserLookup users;
    private final TransactionTemplate transaction;

    public QuestionBulkUpdateServiceImpl(QuestionBulkUpdateRepository questions, QuizPublicationRepository authors,
                                         AuthenticatedUserLookup users, PlatformTransactionManager transactionManager) {
        this.questions = questions;
        this.authors = authors;
        this.users = users;
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public List<Item> update(List<UUID> questionIds, Difficulty difficulty, List<UUID> addTagIds) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || TRUST.isAnonymous(authentication)) {
            throw new UnauthorizedException("Authentication required");
        }
        if (!validIds(questionIds, MAX_QUESTIONS)
                || (addTagIds != null && !validIds(addTagIds, MAX_TAGS))
                || (difficulty == null && addTagIds == null)) {
            throw new ValidationException("Supply unique question IDs and a difficulty or unique tag IDs to add");
        }

        List<UUID> tagIds = addTagIds == null ? List.of() : List.copyOf(addTagIds);
        UUID userId;
        try {
            userId = execute(() -> {
                UUID authenticatedId = users.lockActiveUserId(authentication.getName())
                        .orElseThrow(() -> new ForbiddenException("QUESTION_UPDATE is required"));
                if (authorizedActor(authenticatedId) == null) {
                    throw new ForbiddenException("QUESTION_UPDATE is required");
                }
                if (!questions.tagsExist(tagIds, false)) {
                    throw new ValidationException("One or more requested tags are unavailable");
                }
                return authenticatedId;
            });
        } catch (DataAccessException | TransactionException failure) {
            throw new ResponseStatusException(SERVICE_UNAVAILABLE, "Question updates are temporarily unavailable");
        }

        var results = new ArrayList<Item>(questionIds.size());
        for (UUID questionId : questionIds) {
            Outcome outcome;
            try {
                outcome = execute(() -> updateOne(userId, questionId, difficulty, tagIds));
            } catch (DataAccessException | TransactionException failure) {
                outcome = failure instanceof ConcurrencyFailureException || DatabaseConflictException.from(failure).isPresent()
                        ? Outcome.CONFLICT : Outcome.UNAVAILABLE;
            }
            results.add(new Item(questionId, outcome));
        }
        return List.copyOf(results);
    }

    private Outcome updateOne(UUID userId, UUID questionId, Difficulty difficulty, List<UUID> tagIds) {
        Actor actor = authorizedActor(userId);
        if (actor == null) return Outcome.NOT_FOUND;

        var memberships = questions.memberships(questionId, false);
        var initial = questions.question(questionId, false).orElse(null);
        if (initial == null || !mayEdit(actor, questions.activeQuizOwners(memberships, false), initial.confirmedOwner())) {
            return Outcome.NOT_FOUND;
        }

        // Follow publication's lock order: quiz, membership, then question. Recheck membership
        // after locking the question because a new link may have committed between these reads.
        var owners = questions.activeQuizOwners(memberships, true);
        if (!memberships.isEmpty() && !memberships.equals(questions.memberships(questionId, true))) {
            return Outcome.CONFLICT;
        }
        var question = questions.question(questionId, true).orElse(null);
        if (!memberships.equals(questions.memberships(questionId, false))) return Outcome.CONFLICT;
        if (question == null || !mayEdit(actor, owners, question.confirmedOwner())) return Outcome.NOT_FOUND;
        if (!questions.tagsExist(tagIds, true)) return Outcome.TAGS_UNAVAILABLE;

        var level = question.difficultyLevel();
        if (level != null && level.conflictsWithLegacyEdit(difficulty)) return Outcome.CONFLICT;
        var effectiveDifficulty = difficulty == null ? question.difficulty() : difficulty;
        boolean difficultyChanged = effectiveDifficulty != question.difficulty();
        int added = questions.addMissingTags(questionId, tagIds);
        if (added == 0 && !difficultyChanged) return Outcome.UNCHANGED;
        questions.updateMetadata(questionId, effectiveDifficulty,
                difficultyChanged && level != null ? DifficultyLevel.fromLegacy(effectiveDifficulty) : level);
        return Outcome.UPDATED;
    }

    private Actor authorizedActor(UUID userId) {
        return authors.actorById(userId)
                .filter(actor -> actor.permissions().contains(PermissionName.QUESTION_UPDATE.name())).orElse(null);
    }

    private static boolean mayEdit(Actor actor, List<UUID> quizOwners, UUID sourceOwner) {
        return actor.permissions().contains(PermissionName.QUIZ_MODERATE.name())
                || actor.permissions().contains(PermissionName.QUESTION_ADMIN.name())
                || (quizOwners.isEmpty() ? actor.id().equals(sourceOwner) : quizOwners.stream().allMatch(actor.id()::equals));
    }

    private static boolean validIds(List<UUID> ids, int limit) {
        return ids != null && !ids.isEmpty() && ids.size() <= limit
                && ids.stream().noneMatch(Objects::isNull) && new HashSet<>(ids).size() == ids.size();
    }

    private <T> T execute(Supplier<T> body) {
        return transaction.execute(status -> {
            try {
                return body.get();
            } catch (DataAccessException failure) {
                throw SafeDataAccess.sanitize(failure);
            }
        });
    }
}
