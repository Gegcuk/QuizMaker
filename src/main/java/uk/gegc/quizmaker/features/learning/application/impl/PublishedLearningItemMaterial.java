package uk.gegc.quizmaker.features.learning.application.impl;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.attempt.application.ParticipantFormProjector;
import uk.gegc.quizmaker.features.attempt.application.StableResponseNormalizer;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ResponseAcceptanceException;
import uk.gegc.quizmaker.features.learning.application.*;
import uk.gegc.quizmaker.features.learning.domain.model.*;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.application.QuestionContractRegistry;
import uk.gegc.quizmaker.features.question.application.contract.ResolvedQuestionContracts;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningFormException.Reason.*;
import static uk.gegc.quizmaker.features.learning.domain.model.LearningFormException.require;

/** Reads only selected immutable revisions, after the owning service has checked current source access. */
@Service
@ConditionalOnProperty(name = "quizmaker.learning.sessions-enabled", havingValue = "true")
public class PublishedLearningItemMaterial implements LearningItemMaterial, LearningFormContent {
    private final LearningPublicationItems publications;
    private final QuestionContractRegistry contracts;
    private final LearningSetService sets;
    private final List<LearningSessionSourceVerifier> authorities;

    public PublishedLearningItemMaterial(LearningPublicationItems publications, QuestionContractRegistry contracts,
            LearningSetService sets, List<LearningSessionSourceVerifier> authorities) {
        this.publications = publications;
        this.contracts = contracts;
        this.sets = sets;
        this.authorities = List.copyOf(authorities);
    }

    @Override public List<LearningForm.Item> describe(UUID learner, LearningSession.Source source, List<UUID> questions) {
        var selected = publications.firstOccurrences(learner, source, questions);
        return questions.stream().map(id -> {
            var row = selected.get(id);
            require(row != null, SOURCE_UNAVAILABLE);
            var content = content(row);
            return new LearningForm.Item(row.sourceItemId(), id, row.question().schemaVersion(),
                    row.binding().response(), LearningFormContent.optionIds(content));
        }).toList();
    }

    @Override public List<LearningForm.Item> describeNested(UUID learner, List<LearningPublicationItems.Reference> questions) {
        var selected = publications.occurrences(learner, questions, true);
        return questions.stream().map(reference -> {
            var row = selected.get(reference);
            require(row != null, SOURCE_UNAVAILABLE);
            return new LearningForm.Item(row.sourceItemId(), reference.id(), row.question().schemaVersion(),
                    row.binding().response(), LearningFormContent.optionIds(content(row)), reference.publication(), UUID.randomUUID());
        }).toList();
    }

    @Override public void authorizeNested(LearningSession session, List<LearningForm.Item> items) {
        sets.read(session.setId());
        var sources = items.stream().map(LearningForm.Item::publication).distinct().toList();
        require(authorities.size() == 1 && authorities.get(0).allowsAll(session.learnerId(), sources), SOURCE_UNAVAILABLE);
    }

    @Override public List<PresentedItem> read(LearningSession session, List<LearningForm.Item> items) {
        if (session.setId() != null) {
            var selected = publications.occurrences(session.learnerId(), items.stream().map(this::reference).toList(), false);
            return items.stream().map(item -> presented(item, selected.get(reference(item)))).toList();
        }
        var selected = publications.savedOccurrences(session.learnerId(), session.source(),
                items.stream().map(LearningForm.Item::sourceItemId).toList());
        return items.stream().map(item -> presented(item, selected.get(item.sourceItemId()))).toList();
    }

    private LearningPublicationItems.Reference reference(LearningForm.Item item) {
        return new LearningPublicationItems.Reference(item.publication(), item.sourceItemId());
    }

    private PresentedItem presented(LearningForm.Item item, LearningPublicationItems.Item row) {
        require(row != null, CORRUPT);
        var safe = content(row);
        require(row.question().id().equals(item.questionRevisionId()) && item.response().equals(row.binding().response())
                && item.questionSchemaVersion() == row.question().schemaVersion(), CORRUPT);
        return new PresentedItem(item, row.question().questionText(),
                ParticipantFormProjector.orderedContent(row.question().type(), safe, item.optionIds()));
    }

    @Override public String validateResponse(LearningSession session, LearningForm.Item item, JsonNode response) {
        var row = publications.savedOccurrences(session.learnerId(), item.publicationOr(session.source()), List.of(item.sourceItemId()))
                .get(item.sourceItemId());
        require(row != null && row.question() != null && row.question().id().equals(item.questionRevisionId())
                && row.question().schemaVersion() == item.questionSchemaVersion()
                && row.binding().response().equals(item.response()), CORRUPT);
        var question = row.question();
        var retainedOptionIds = question.options().stream().map(option -> option.id()).collect(Collectors.toSet());
        require(retainedOptionIds.equals(Set.copyOf(item.optionIds())), CORRUPT);
        var resolved = resolve(row);
        // The same retained-content validation as GET, before any request-specific checks.
        content(row, resolved);
        require(question.type().name().equals(response.path("type").asText()), INVALID_INPUT);
        try {
            var stable = StableResponseNormalizer.canonical(question.type(), response);
            StableResponseNormalizer.bind(question, resolved, stable);
            return stable.toString();
        } catch (ResponseAcceptanceException failure) {
            throw new LearningFormException(switch (failure.reason()) {
                case INVALID_INPUT -> INVALID_INPUT;
                case UNSUPPORTED -> UNSUPPORTED_VERSION;
                default -> CORRUPT;
            });
        } catch (QuestionContractException failure) {
            throw new LearningFormException(INVALID_INPUT);
        }
    }

    private ParticipantContent content(LearningPublicationItems.Item row) {
        return content(row, resolve(row));
    }

    private ResolvedQuestionContracts resolve(LearningPublicationItems.Item row) {
        require(row.question() != null, CORRUPT);
        var question = row.question();
        // These routes have no current-authority image reader. Do not drop required material or expose stored URLs.
        require(question.attachmentUrl() == null && question.attachmentAssetId() == null, SOURCE_UNAVAILABLE);
        try {
            return contracts.resolve(row.binding());
        } catch (ContractResolutionException failure) {
            throw contentFailure(failure);
        }
    }

    private ParticipantContent content(LearningPublicationItems.Item row, ResolvedQuestionContracts resolved) {
        ParticipantContent content;
        try {
            content = resolved.response().participantContent(row.question());
        } catch (QuestionContractException invalidStoredContent) {
            throw new LearningFormException(CORRUPT);
        } catch (ContractResolutionException failure) {
            throw contentFailure(failure);
        }
        require(content != null && !(content instanceof ParticipantContent.Hotspot), SOURCE_UNAVAILABLE);
        if (content instanceof ParticipantContent.Matching matching) {
            require(java.util.stream.Stream.concat(matching.left().stream(), matching.right().stream())
                    .noneMatch(option -> option.image() != null), SOURCE_UNAVAILABLE);
        }
        if (content instanceof ParticipantContent.Compliance compliance) {
            require(compliance.statements().stream().noneMatch(statement -> statement.image() != null), SOURCE_UNAVAILABLE);
        }
        return content;
    }

    private static LearningFormException contentFailure(ContractResolutionException failure) {
        return new LearningFormException(switch (failure.reason()) {
            case UNSUPPORTED_CONTRACT -> UNSUPPORTED_VERSION;
            case PERSISTENCE_UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
            case REVISION_UNAVAILABLE -> SOURCE_UNAVAILABLE;
            default -> CORRUPT;
        });
    }
}
