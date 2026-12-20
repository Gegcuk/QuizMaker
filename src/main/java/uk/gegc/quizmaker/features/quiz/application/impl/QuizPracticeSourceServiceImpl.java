package uk.gegc.quizmaker.features.quiz.application.impl;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPracticeSourceRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException.Reason.UNAVAILABLE;

@Service
@Transactional(propagation = Propagation.MANDATORY)
public class QuizPracticeSourceServiceImpl implements QuizPracticeSourceService {
    private final QuizPracticeSourceRepository source;
    private final QuizRevisionRepository revisions;
    public QuizPracticeSourceServiceImpl(QuizPracticeSourceRepository source, QuizRevisionRepository revisions) {
        this.source = source; this.revisions = revisions;
    }

    @Override public Access lockAccess(UUID actor, UUID quizId) {
        return lockAccess(actor, quizId, false);
    }

    @Override public Access lockPublicPracticeAccess(UUID actor, UUID quizId) {
        return lockAccess(actor, quizId, true);
    }

    private Access lockAccess(UUID actor, UUID quizId, boolean requireCreate) {
        if (actor == null || quizId == null || !source.lockActiveUser(actor)) throw new PublicationException(UNAVAILABLE);
        var permissions = source.lockPermissions(actor);
        if (requireCreate && !permissions.contains(PermissionName.ATTEMPT_CREATE.name())) throw new PublicationException(UNAVAILABLE);
        var quiz = source.lockSource(quizId).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        boolean owner = actor.equals(quiz.ownerId());
        // Match QuestionController's UPDATE gate and QuestionService's all-associated-quiz edit
        // authority. These effective permissions cover every question, including correct answers.
        // QUIZ_UPDATE, QUIZ_ADMIN, metadata editing and a role name alone do not meet that contract.
        if (!owner && !fullEditor(permissions)) throw new PublicationException(UNAVAILABLE);
        return new Access(quizId, quiz.ownerId(), owner, quiz.timerEnabled(), quiz.currentRevisionId(), quiz.publicationVersion());
    }

    @Override public ParticipantAccess lockParticipantAccess(UUID actor, UUID quizId, PermissionName operationPermission) {
        return findParticipantAccess(actor, quizId, operationPermission)
                .orElseThrow(() -> new PublicationException(UNAVAILABLE));
    }

    @Override public Optional<ParticipantAccess> findParticipantAccess(UUID actor, UUID quizId,
                                                                       PermissionName operationPermission) {
        if (actor == null || quizId == null || (operationPermission != PermissionName.ATTEMPT_READ
                && operationPermission != PermissionName.ATTEMPT_CREATE) || !source.lockActiveUser(actor)) {
            return Optional.empty();
        }
        var permissions = source.lockPermissions(actor);
        if (!permissions.contains(operationPermission.name())) return Optional.empty();
        return source.lockQuiz(quizId)
                .filter(quiz -> actor.equals(quiz.ownerId()) || fullEditor(permissions))
                .map(quiz -> new ParticipantAccess(quiz.ownerId(), permissions.contains(PermissionName.ATTEMPT_CREATE.name())));
    }

    private static boolean fullEditor(Set<String> permissions) {
        return permissions.contains("QUESTION_UPDATE")
                && (permissions.contains("QUIZ_MODERATE") || permissions.contains("QUESTION_ADMIN"));
    }

    @Override public QuizRevision readRevision(Access access, UUID revisionId) {
        if (access == null || revisionId == null) throw new PublicationException(UNAVAILABLE);
        // Called by the RC start owner after lockAccess has stabilized publication and authority.
        return readRevision(access.ownerId(), access.quizId(), revisionId);
    }

    @Override public QuizRevision readPublishedStructure(Access access, UUID revisionId) {
        var revision = readRevision(access, revisionId);
        if (!revision.structured() || !source.hasPublishedStructure(revisionId, access.currentRevisionId())) {
            throw new PublicationException(UNAVAILABLE);
        }
        return revision;
    }

    @Override public PublishedRevision lockPublishedRevision(UUID revisionId) {
        var locked = source.lockPublishedRevision(revisionId).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        return new PublishedRevision(locked.quizId(), locked.ownerId(), revisionId, locked.title());
    }

    @Override public PublishedRevision lockPublishedScenario(UUID revisionId) {
        var locked = source.lockPublishedScenario(revisionId).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        return new PublishedRevision(locked.quizId(), locked.ownerId(), revisionId, locked.title());
    }

    @Override public QuizRevision readRevision(PublishedRevision source) {
        return readRevision(source.ownerId(), source.quizId(), source.revisionId());
    }

    private QuizRevision readRevision(UUID ownerId, UUID quizId, UUID revisionId) {
        var revision = revisions.findById(ownerId, revisionId).orElseThrow(() -> new PublicationException(UNAVAILABLE));
        if (!revision.quizId().equals(quizId)) throw new PublicationException(UNAVAILABLE);
        return revision;
    }
}
