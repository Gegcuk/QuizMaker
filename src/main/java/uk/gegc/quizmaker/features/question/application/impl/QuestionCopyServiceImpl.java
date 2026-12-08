package uk.gegc.quizmaker.features.question.application.impl;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gegc.quizmaker.features.media.application.RetainedImageService;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionCopyException;
import uk.gegc.quizmaker.features.question.application.QuestionCopyService;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionCopyRepository;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionCopyRepository.Command;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionCopyRepository.CommandReceipt;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionCopyRepository.Operation;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static uk.gegc.quizmaker.features.question.application.QuestionCopyException.Reason.*;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class QuestionCopyServiceImpl implements QuestionCopyService {
    private static final Set<String> COPY_PERMISSIONS = Set.of("QUESTION_READ", "QUESTION_CREATE", "QUIZ_UPDATE");
    private static final Set<String> GRANT_PERMISSIONS = Set.of("QUESTION_READ", "QUESTION_UPDATE");
    private static final AuthenticationTrustResolverImpl TRUST = new AuthenticationTrustResolverImpl();

    private final QuizPublicationRepository quizzes;
    private final QuestionSourceScopeRepository sources;
    private final QuestionCopyRepository copies;
    private final QuestionHandlerFactory handlers;
    private final RetainedImageService images;
    private final Clock clock;

    @Override
    public void grant(Scope scope, UUID recipientId, UUID commandId) {
        changeGrant(scope, recipientId, commandId, Operation.GRANT);
    }

    @Override
    public void revoke(Scope scope, UUID recipientId, UUID commandId) {
        changeGrant(scope, recipientId, commandId, Operation.REVOKE);
    }

    private void changeGrant(Scope scope, UUID recipientId, UUID commandId, Operation operation) {
        var current = lockContext(scope, commandId);
        UUID actorId = current.actor().id();
        if (!current.sourceOwnerId().equals(actorId) || !current.actor().permissions().containsAll(GRANT_PERMISSIONS)) {
            throw new QuestionCopyException(NOT_FOUND);
        }
        if (recipientId == null || recipientId.equals(actorId)) throw new QuestionCopyException(INVALID);

        if (operation == Operation.GRANT
                && !canCreateReadableCopy(new Actor(recipientId, sources.lockPermissionNames(recipientId)),
                        current.quizOwnerId())) {
            throw new QuestionCopyException(NOT_FOUND);
        }
        var command = new Command(actorId, commandId, scope, recipientId, operation);
        if (!reserve(command).completed()) {
            copies.setGrant(scope, actorId, recipientId, operation == Operation.GRANT);
            copies.complete(command, null);
        }
    }

    @Override
    public CopyReceipt copy(Scope scope, UUID commandId) {
        var current = lockContext(scope, commandId);
        UUID actorId = current.actor().id();
        if (!canAuthorCopy(current.actor(), current.quizOwnerId())
                || (!actorId.equals(current.sourceOwnerId()) && !copies.activeGrant(scope, current.sourceOwnerId(), actorId))) {
            throw new QuestionCopyException(NOT_FOUND);
        }
        var command = new Command(actorId, commandId, scope, actorId, Operation.COPY);
        if (!canReadPrivateQuiz(current.actor(), current.quizOwnerId())) {
            return copies.publishedCommandReceipt(command)
                    .map(receipt -> matchingCommand(command, receipt))
                    .filter(CommandReceipt::completed)
                    .orElseThrow(() -> new QuestionCopyException(NOT_FOUND)).copy();
        }
        var reserved = reserve(command);
        if (reserved.completed()) return reserved.copy();
        if (!copies.isEditableDraft(scope.quizId())) throw new QuestionCopyException(NOT_FOUND);

        var source = copies.sourceContent(scope.questionId());
        var ids = retainedAssets(source);
        var copy = copies.insertCopy(command, clock.instant());
        try {
            if (!ids.isEmpty()) {
                images.copyBindings(scope.questionId(), copy.questionId(), ids,
                        current.sourceOwner(), copies.lockActiveUsername(actorId).orElseThrow(
                                () -> new QuestionCopyException(NOT_FOUND)));
            }
        } catch (ResourceNotFoundException unavailable) {
            throw new QuestionCopyException(UNSUPPORTED_CONTENT);
        }
        copies.complete(command, copy);
        return copy;
    }

    private static boolean canCreateReadableCopy(Actor actor, UUID quizOwner) {
        return canAuthorCopy(actor, quizOwner) && canReadPrivateQuiz(actor, quizOwner);
    }

    private static boolean canAuthorCopy(Actor actor, UUID quizOwner) {
        var permissions = actor.permissions();
        return permissions.containsAll(COPY_PERMISSIONS) && (actor.id().equals(quizOwner)
                || permissions.contains("QUIZ_MODERATE") || permissions.contains("QUESTION_ADMIN"));
    }

    private static boolean canReadPrivateQuiz(Actor actor, UUID quizOwner) {
        return actor.id().equals(quizOwner) || actor.elevated();
    }

    private Context lockContext(Scope scope, UUID commandId) {
        if (!Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                TransactionDefinition.ISOLATION_READ_COMMITTED)) {
            throw new IllegalStateException("Question copy requires READ_COMMITTED");
        }
        if (scope == null || scope.quizId() == null || scope.questionId() == null || commandId == null) {
            throw new QuestionCopyException(INVALID);
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || TRUST.isAnonymous(authentication)) {
            throw new QuestionCopyException(NOT_FOUND);
        }
        var actor = quizzes.actor(authentication.getName()).orElseThrow(() -> new QuestionCopyException(NOT_FOUND));
        var quiz = quizzes.draft(scope.quizId(), false).orElseThrow(() -> new QuestionCopyException(NOT_FOUND));
        // The source row serializes source edits, grant/revoke and fresh copies.
        var sourceRows = sources.lockForConfirmation(List.of(scope.questionId()));
        if (sourceRows.size() != 1 || sourceRows.get(0).ownerId() == null || !copies.lockMembership(scope)) {
            throw new QuestionCopyException(NOT_FOUND);
        }
        UUID ownerId = sourceRows.get(0).ownerId();
        var owner = copies.lockActiveUsername(ownerId).orElseThrow(() -> new QuestionCopyException(NOT_FOUND));
        return new Context(actor, quiz.ownerId(), ownerId, owner);
    }

    private CommandReceipt reserve(Command command) {
        return matchingCommand(command, copies.reserve(command, clock.instant()));
    }

    private static CommandReceipt matchingCommand(Command command, CommandReceipt receipt) {
        if (!command.equals(receipt.command())) throw new QuestionCopyException(CONFLICT);
        return receipt;
    }

    private Set<UUID> retainedAssets(QuestionCopyRepository.SourceContent source) {
        try {
            var content = handlers.readValidatedContent(QuestionType.valueOf(source.type()), source.json());
            Set<UUID> assets = new HashSet<>();
            if (source.attachmentId() != null) {
                assets.add(source.attachmentId());
            } else if (source.attachmentUrl() != null && !source.attachmentUrl().isBlank()) {
                throw new QuestionCopyException(UNSUPPORTED_CONTENT);
            }
            collectAssets(content, source.attachmentId(), assets);
            return assets;
        } catch (QuestionContractException | IllegalArgumentException invalid) {
            throw new QuestionCopyException(UNSUPPORTED_CONTENT);
        }
    }

    private static void collectAssets(JsonNode node, UUID rootAttachment, Set<UUID> assets) {
        if (node.isObject()) {
            if (node.hasNonNull("media")) {
                var asset = node.path("media").path("assetId");
                if (!asset.isTextual()) throw new QuestionCopyException(UNSUPPORTED_CONTENT);
                assets.add(UUID.fromString(asset.textValue()));
            } else if (node.hasNonNull("imageUrl") && rootAttachment == null) {
                throw new QuestionCopyException(UNSUPPORTED_CONTENT);
            }
        }
        if (node.isContainerNode()) node.elements().forEachRemaining(child -> collectAssets(child, null, assets));
    }

    private record Context(Actor actor, UUID quizOwnerId, UUID sourceOwnerId, String sourceOwner) { }
}
