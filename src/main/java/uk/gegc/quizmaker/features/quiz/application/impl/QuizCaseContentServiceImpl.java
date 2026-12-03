package uk.gegc.quizmaker.features.quiz.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.documentProcess.application.DocumentTextSelection;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentPublication;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentReader;
import uk.gegc.quizmaker.features.quiz.application.QuizSectionAuthoring;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.*;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.PublicationException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionIntegrityException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.Actor;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuestionSourceScopeRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizCaseContentRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizCaseContentRepository.NewText;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizPublicationRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;

import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.quiz.application.impl.QuizPublicationAccess.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.Reason.*;
import static uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException.require;

@Service
public class QuizCaseContentServiceImpl implements QuizCaseContentPublication, QuizCaseContentReader, QuizSectionAuthoring {
    private final QuizPublicationRepository quizzes;
    private final QuestionSourceScopeRepository questionSources;
    private final QuizRevisionRepository revisions;
    private final QuizCaseContentRepository contents;
    private final DocumentTextSelection documents;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final TransactionTemplate publishTransaction;
    private final TransactionTemplate readTransaction;

    public QuizCaseContentServiceImpl(QuizPublicationRepository quizzes, QuestionSourceScopeRepository questionSources,
                                      QuizRevisionRepository revisions, QuizCaseContentRepository contents,
                                      DocumentTextSelection documents, MeterRegistry metrics,
                                      PlatformTransactionManager transactions, Clock clock) {
        this.quizzes = quizzes;
        this.questionSources = questionSources;
        this.revisions = revisions;
        this.contents = contents;
        this.documents = documents;
        this.metrics = metrics;
        this.clock = clock;
        publishTransaction = new TransactionTemplate(transactions);
        publishTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        readTransaction = new TransactionTemplate(transactions);
        readTransaction.setReadOnly(true);
    }

    @Override
    public Receipt publish(Command command) {
        var source = command == null ? "unknown" : sourceLabel(command.sourcesByCaseId().values().stream()
                .map(Source::kind).collect(Collectors.toSet()));
        return publish(source, () -> publishInTransaction(command));
    }

    @Override
    public Published publish(QuizSectionAuthoring.Publication command) {
        require(command != null, INVALID_INPUT);
        var source = sourceLabel(command.sections().stream().flatMap(section -> section.cases().stream())
                .map(block -> block.source().kind()).collect(Collectors.toSet()));
        int revisionFormat = command.revisionSchemaVersion();
        publish(source, () -> publishAuthorRevision(command, revisionFormat));
        return new Published(command.quizId(), command.revisionId(), revisionFormat);
    }

    private Receipt publish(String source, Supplier<Receipt> command) {
        String outcome = "unknown_outcome";
        class TransactionFailure { CaseContentException cause; }
        var known = new TransactionFailure();
        try {
            require(!TransactionSynchronizationManager.isActualTransactionActive(), TRANSACTION_NOT_ALLOWED);
            var receipt = publishTransaction.execute(status -> {
                try {
                    return command.get();
                } catch (RuntimeException failure) {
                    known.cause = translate(failure);
                    throw known.cause;
                }
            });
            outcome = receipt.replayed() ? "replayed" : "committed";
            return receipt;
        } catch (RuntimeException failure) {
            var reported = failure instanceof CaseContentException bounded
                    && (bounded.reason() == INVALID_INPUT || bounded.reason() == TRANSACTION_NOT_ALLOWED
                    || known.cause == bounded) ? bounded : new CaseContentException(UNKNOWN_OUTCOME);
            outcome = label(reported.reason());
            throw reported;
        } finally {
            record("publish", source, outcome);
        }
    }

    private Receipt publishInTransaction(Command command) {
        require(command != null, INVALID_INPUT);
        QuizRevision revision = command.revision();
        var actor = quizzes.actor(principal()).orElseThrow(() -> new CaseContentException(UNAVAILABLE));
        var quiz = authorized(quizzes, actor, revision.quizId(), true);
        require(revision.ownerId().equals(quiz.ownerId()), UNAVAILABLE);

        var fingerprint = CaseContentFingerprint.sources(command);
        var saved = contents.publication(revision.id());
        if (saved.isPresent()) {
            require(actor.id().equals(saved.get().actorId())
                    && MessageDigest.isEqual(fingerprint, saved.get().sourceFingerprint()), IDENTITY_CONFLICT);
            require(revisions.findByIdForShare(quiz.ownerId(), revision.id()).filter(revision::equals).isPresent(),
                    IDENTITY_CONFLICT);
            return new Receipt(revision.id(), true);
        }

        return persist(revision, command.sourcesByCaseId(), actor, fingerprint);
    }

    private Receipt publishAuthorRevision(QuizSectionAuthoring.Publication request, int revisionFormat) {
        var actor = quizzes.actor(principal()).orElseThrow(() -> new CaseContentException(UNAVAILABLE));
        var quiz = authorized(quizzes, actor, request.quizId(), true);
        var fingerprint = CaseContentFingerprint.authorRequest(request);
        var saved = contents.publication(request.revisionId());
        if (saved.isPresent()) {
            require(actor.id().equals(saved.get().actorId())
                    && MessageDigest.isEqual(fingerprint, saved.get().sourceFingerprint()), IDENTITY_CONFLICT);
            return new Receipt(request.revisionId(), true);
        }

        require(quizzes.revision(quiz.id(), request.baseRevisionId()).isPresent(), UNAVAILABLE);
        var base = revisions.findById(quiz.ownerId(), request.baseRevisionId())
                .filter(revision -> revision.quizId().equals(quiz.id()) && revision.flat())
                .orElseThrow(() -> new CaseContentException(UNAVAILABLE));
        var byQuestion = base.items().stream().collect(Collectors.toMap(item -> item.question().id(), item -> item.question()));
        var requested = request.sections().stream().flatMap(section -> section.questionRevisionIds().stream())
                .collect(Collectors.toSet());
        require(byQuestion.keySet().equals(requested), INVALID_STRUCTURE);

        List<QuizRevision.Item> items = new ArrayList<>();
        List<RevisionSection> sections = new ArrayList<>();
        List<RevisionCaseBlock> cases = new ArrayList<>();
        Map<UUID, Source> sources = new HashMap<>();
        for (var section : request.sections()) {
            var sectionId = UUID.randomUUID();
            Map<UUID, UUID> itemIds = new LinkedHashMap<>();
            for (var questionId : section.questionRevisionIds()) {
                var itemId = UUID.randomUUID();
                items.add(new QuizRevision.Item(itemId, items.size(), byQuestion.get(questionId)));
                itemIds.put(questionId, itemId);
            }
            sections.add(new RevisionSection(sectionId, 1, sections.size(), section.title(), section.instructions(),
                    List.copyOf(itemIds.values())));
            for (int position = 0; position < section.cases().size(); position++) {
                var block = section.cases().get(position);
                var caseId = UUID.randomUUID();
                cases.add(new RevisionCaseBlock(caseId, 1, sectionId, position, UUID.randomUUID(), block.atomic(),
                        block.questionRevisionIds().stream().map(itemIds::get).toList()));
                sources.put(caseId, block.source());
            }
        }
        var revision = new QuizRevision(request.revisionId(), quiz.id(), quiz.ownerId(), revisionFormat, base.title(),
                base.description(), clock.instant(), items, sections, cases);
        return persist(revision, sources, actor, fingerprint);
    }

    private Receipt persist(QuizRevision revision, Map<UUID, Source> sources, Actor actor, byte[] fingerprint) {
        requireQuestionSources(questionSources, actor,
                revision.items().stream().map(item -> item.question().questionId()).distinct().toList());
        var texts = materialize(revision.caseBlocks(), sources, actor.id());
        revisions.insert(revision);
        // The publication receipt is also retained for sections without case bindings.
        contents.insert(revision.id(), new QuizCaseContentRepository.Publication(actor.id(), fingerprint), texts);
        return new Receipt(revision.id(), false);
    }

    private List<NewText> materialize(List<RevisionCaseBlock> caseBlocks, Map<UUID, Source> sources, UUID actor) {
        var byDocument = new HashMap<DocumentVersion, List<RevisionCaseBlock>>();
        var texts = new ArrayList<NewText>(caseBlocks.size());
        for (var block : caseBlocks) {
            var source = sources.get(block.id());
            if (source instanceof Direct direct) {
                texts.add(new NewText(binding(block), direct.text(), Kind.DIRECT, null, null));
            } else if (source instanceof Document document) {
                var version = new DocumentVersion(document.documentId(), document.sourceVersion());
                byDocument.computeIfAbsent(version, ignored -> new ArrayList<>()).add(block);
            }
        }
        var versions = byDocument.keySet().stream().sorted(Comparator
                .comparing(DocumentVersion::id).thenComparingLong(DocumentVersion::version)).toList();
        for (var version : versions) {
            var blocks = byDocument.get(version);
            var ranges = blocks.stream().flatMap(block -> documentSource(sources, block).ranges().stream())
                    .map(range -> new DocumentTextSelection.Range(range.start(), range.end())).toList();
            var slices = documents.select(actor, version.id(), version.version(), ranges);
            int offset = 0;
            for (var block : blocks) {
                int next = offset + documentSource(sources, block).ranges().size();
                String passage = String.join(SEPARATOR, slices.subList(offset, next));
                texts.add(new NewText(binding(block), passage, Kind.DOCUMENT, version.id(), version.version()));
                offset = next;
            }
        }
        require(texts.stream().mapToLong(text -> textBytes(text.passage())).sum() <= REVISION_BYTES,
                LIMIT_EXCEEDED);
        return texts;
    }

    private static Document documentSource(Map<UUID, Source> sources, RevisionCaseBlock block) {
        return (Document) sources.get(block.id());
    }

    private static Binding binding(RevisionCaseBlock block) {
        return new Binding(block.id(), block.stimulusRevisionId());
    }

    @Override
    public AuthorRevision read(UUID quizId, UUID revisionId) {
        require(quizId != null && revisionId != null, INVALID_INPUT);
        String outcome = "unavailable";
        String revisionFormat = "unknown";
        try {
            var result = publishTransaction.execute(status -> {
                var actor = quizzes.actor(principal()).orElseThrow(() -> new CaseContentException(UNAVAILABLE));
                var quiz = authorized(quizzes, actor, quizId, false);
                var layout = revisions.findAuthorLayout(quizId, quiz.ownerId(), revisionId)
                        .orElseThrow(() -> new CaseContentException(UNAVAILABLE));
                var passages = read(new ReadScope(quizId, revisionId, quiz.ownerId()), layout.bindings());
                return new AuthorRevision(quizId, layout.schemaVersion(), layout.structure(), layout.questionRevisions(),
                        passages.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                                entry -> entry.getKey().caseId(), Map.Entry::getValue)));
            });
            revisionFormat = switch (result.revisionSchemaVersion()) {
                case 1 -> "1";
                case 2 -> "2";
                case 3 -> "3";
                default -> "unknown";
            };
            outcome = "found";
            return result;
        } catch (RevisionIntegrityException failure) {
            var reason = switch (failure.reason()) {
                case UNSUPPORTED_VERSION -> CONTENT_UNAVAILABLE;
                case PERSISTENCE_UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
                default -> CORRUPT_STRUCTURE;
            };
            outcome = label(reason);
            throw new CaseContentException(reason);
        } catch (RuntimeException failure) {
            var reported = translate(failure);
            outcome = label(reported.reason());
            throw reported;
        } finally {
            record("author_read", "unknown", outcome, revisionFormat);
        }
    }

    @Override
    public Map<Binding, Snapshot> read(ReadScope scope, Set<Binding> bindings) {
        String source = "unknown";
        String outcome = "persistence_unavailable";
        try {
            require(scope != null && bindings != null && bindings.stream().noneMatch(Objects::isNull),
                    INVALID_INPUT);
            var requested = Set.copyOf(bindings);
            if (requested.isEmpty()) {
                outcome = "empty";
                return Map.of();
            }
            var saved = readTransaction.execute(status -> contents.read(scope, requested));
            require(saved.keySet().equals(requested)
                    && saved.values().stream().allMatch(text -> text.snapshot().version() == VERSION),
                    CONTENT_UNAVAILABLE);
            source = sourceLabel(saved.values().stream().map(QuizCaseContentRepository.SavedText::kind)
                    .collect(Collectors.toSet()));
            outcome = "found";
            return saved.entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
                    entry -> entry.getValue().snapshot()));
        } catch (RuntimeException failure) {
            var reported = translate(failure);
            outcome = label(reported.reason());
            throw reported;
        } finally {
            record("read", source, outcome);
        }
    }

    @Override
    public void requireAvailable(ReadScope scope, Set<UUID> caseIds) {
        try {
            require(scope != null && caseIds != null && caseIds.stream().noneMatch(Objects::isNull), INVALID_INPUT);
            var requested = Set.copyOf(caseIds);
            if (requested.isEmpty()) return;
            readTransaction.executeWithoutResult(status ->
                    require(contents.findAvailableCaseIds(scope, requested).equals(requested), CONTENT_UNAVAILABLE));
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
    }

    private static CaseContentException translate(RuntimeException failure) {
        if (failure instanceof CaseContentException bounded) return bounded;
        if (failure instanceof PublicationException denied) {
            return new CaseContentException(denied.reason() == PublicationException.Reason.UNAUTHENTICATED
                    ? UNAUTHENTICATED : UNAVAILABLE);
        }
        if (failure instanceof DocumentTextSelection.Failure selection) {
            return new CaseContentException(switch (selection.reason()) {
                case SOURCE_UNAVAILABLE -> SOURCE_UNAVAILABLE;
                case STALE_SOURCE -> STALE_SOURCE;
                case INVALID_SELECTION -> INVALID_SELECTION;
                case PERSISTENCE_UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
            });
        }
        if (failure instanceof RevisionIntegrityException invalid) {
            return new CaseContentException(switch (invalid.reason()) {
                case IDENTITY_CONFLICT -> IDENTITY_CONFLICT;
                case PERSISTENCE_UNAVAILABLE -> PERSISTENCE_UNAVAILABLE;
                default -> INVALID_INPUT;
            });
        }
        if (failure instanceof DuplicateKeyException) return new CaseContentException(IDENTITY_CONFLICT);
        if (failure instanceof DataAccessException) return new CaseContentException(PERSISTENCE_UNAVAILABLE);
        return new CaseContentException(UNKNOWN_OUTCOME);
    }

    private static String sourceLabel(Set<Kind> kinds) {
        if (kinds.isEmpty()) return "none";
        return kinds.size() == 1 ? label(kinds.iterator().next()) : "mixed";
    }

    private static String label(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private void record(String operation, String source, String outcome) {
        record(operation, source, outcome, "unknown");
    }

    private void record(String operation, String source, String outcome, String revisionFormat) {
        try {
            metrics.counter("quiz.case.content", "operation", operation, "source", source, "outcome", outcome,
                            "revision_format", revisionFormat)
                    .increment();
        } catch (RuntimeException ignored) { /* Telemetry cannot affect the outcome. */ }
    }

    private record DocumentVersion(UUID id, long version) { }
}
