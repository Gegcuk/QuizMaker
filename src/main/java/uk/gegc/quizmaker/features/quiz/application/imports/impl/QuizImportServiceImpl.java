package uk.gegc.quizmaker.features.quiz.application.imports.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import uk.gegc.quizmaker.features.media.application.RetainedImageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.Session;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.category.domain.repository.CategoryRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContractException;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.domain.repository.QuestionRepository;
import uk.gegc.quizmaker.features.question.infra.mapping.QuestionImportMapper;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.ImportErrorDto;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.ImportSummaryDto;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.QuestionImportDto;
import uk.gegc.quizmaker.features.quiz.api.dto.imports.QuizImportDto;
import uk.gegc.quizmaker.features.quiz.application.QuizHashCalculator;
import uk.gegc.quizmaker.features.quiz.application.imports.ContentHashUtil;
import uk.gegc.quizmaker.features.quiz.application.imports.ImportParser;
import uk.gegc.quizmaker.features.quiz.application.imports.ImportParserFactory;
import uk.gegc.quizmaker.features.quiz.application.imports.ImportReferenceSnapshot;
import uk.gegc.quizmaker.features.quiz.application.imports.QuizImportService;
import uk.gegc.quizmaker.features.quiz.application.imports.ReferenceResolutionService;
import uk.gegc.quizmaker.features.quiz.application.validation.QuizImportValidationService;
import uk.gegc.quizmaker.features.quiz.config.QuizDefaultsProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.ExportFormat;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizImportOptions;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.UpsertStrategy;
import uk.gegc.quizmaker.features.quiz.domain.model.Visibility;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRepository;
import uk.gegc.quizmaker.features.quiz.infra.mapping.QuizImportAssembler;
import uk.gegc.quizmaker.features.quiz.infra.mapping.QuizMapper;
import uk.gegc.quizmaker.features.tag.domain.model.Tag;
import uk.gegc.quizmaker.features.tag.domain.repository.TagRepository;
import uk.gegc.quizmaker.features.user.domain.model.PermissionName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.exception.DatabaseConflictException;
import uk.gegc.quizmaker.shared.exception.ForbiddenException;
import uk.gegc.quizmaker.shared.exception.ResourceNotFoundException;
import uk.gegc.quizmaker.shared.exception.UnsupportedQuestionTypeException;
import uk.gegc.quizmaker.shared.exception.ValidationException;
import uk.gegc.quizmaker.shared.security.AccessPolicy;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class QuizImportServiceImpl implements QuizImportService {

    private static final String DEFAULT_CATEGORY_DESCRIPTION = "Category created by import";
    private static final int QUESTION_UPDATE_BATCH_SIZE = 20;
    private static final int IMPORT_LOCK_BATCH_SIZE = 500;

    private final ImportParserFactory parserFactory;
    private final QuizImportValidationService validationService;
    private final ReferenceResolutionService referenceResolutionService;
    private final QuizImportAssembler quizImportAssembler;
    private final QuestionImportMapper questionImportMapper;
    private final ContentHashUtil contentHashUtil;
    private final QuizRepository quizRepository;
    private final QuestionRepository questionRepository;
    private final CategoryRepository categoryRepository;
    private final TagRepository tagRepository;
    private final QuizDefaultsProperties quizDefaultsProperties;
    private final UserRepository userRepository;
    private final AccessPolicy accessPolicy;
    private final PlatformTransactionManager transactionManager;
    private final QuizHashCalculator quizHashCalculator;
    private final QuizMapper quizMapper;
    private final RetainedImageService retainedImages;
    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;

    @Override
    public ImportSummaryDto importQuizzes(InputStream input,
                                          ExportFormat format,
                                          QuizImportOptions options,
                                          Authentication authentication) {
        if (input == null) {
            throw new ValidationException("Import input stream is required");
        }
        if (format == null) {
            throw new ValidationException("Import format is required");
        }
        if (options == null) {
            throw new ValidationException("Import options are required");
        }
        if (authentication == null || authentication.getName() == null || authentication.getName().isBlank()) {
            throw new ValidationException("Authenticated user is required for import");
        }

        User actor = resolveUser(authentication.getName());
        boolean hasModerationPermissions = accessPolicy.hasAny(actor, PermissionName.QUIZ_MODERATE, PermissionName.QUIZ_ADMIN);

        ImportParser parser = parserFactory.getParser(format);
        List<QuizImportDto> quizzes = parser.parse(input, options);

        List<ImportErrorDto> errors = new ArrayList<>();
        int created = 0;
        int updated = 0;
        int skipped = 0;
        int failed = 0;

        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        if (options.strategy() == UpsertStrategy.UPSERT_BY_ID && !options.dryRun()) {
            // Avoid locking gaps for absent quiz-question links. Keep the ordered row locks and link recheck.
            template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        }

        try {
            ImportReferenceSnapshot references = preloadReferences(quizzes);
            DryRunCache dryRunCache = options.dryRun() ? new DryRunCache(references) : null;
            for (int i = 0; i < quizzes.size(); i++) {
                QuizImportDto quiz = quizzes.get(i);
                int index = i;
                try {
                    ImportOutcome outcome = template.execute(status ->
                            processSingle(quiz, actor, hasModerationPermissions, options, dryRunCache));
                    if (outcome == ImportOutcome.CREATED) {
                        created++;
                    } else if (outcome == ImportOutcome.UPDATED) {
                        updated++;
                    } else if (outcome == ImportOutcome.SKIPPED) {
                        skipped++;
                    }
                } catch (Exception ex) {
                    failed++;
                    errors.add(importError(index, quiz != null ? quiz.id() : null, ex));
                }
            }
        } finally {
            referenceResolutionService.clearCaches();
        }

        if (options.dryRun()) {
            created = 0;
            updated = 0;
        }

        return new ImportSummaryDto(quizzes.size(), created, updated, skipped, failed, errors);
    }

    private static ImportErrorDto importError(int index, UUID quizId, Exception failure) {
        if (failure instanceof QuestionContractException validation) {
            return new ImportErrorDto(index, quizId, validation.getField(), validation.getMessage(), "ValidationException");
        }
        if (DatabaseConflictException.from(failure).isPresent()
                || failure instanceof ConcurrencyFailureException || failure instanceof LockTimeoutException
                || failure instanceof PessimisticLockException || failure instanceof OptimisticLockException) {
            return new ImportErrorDto(index, quizId, null,
                    "Quiz data changed or is busy. Reload the quiz before retrying the import.", "ImportConflict");
        }
        if (failure instanceof ValidationException || failure instanceof ForbiddenException
                || failure instanceof ResourceNotFoundException || failure instanceof UnsupportedQuestionTypeException) {
            return new ImportErrorDto(index, quizId, null, failure.getMessage(), failure.getClass().getSimpleName());
        }
        if (failure instanceof DataIntegrityViolationException) {
            return new ImportErrorDto(index, quizId, null,
                    "The imported quiz conflicts with stored data.", "DataIntegrityViolationException");
        }
        return new ImportErrorDto(index, quizId, null,
                "The quiz could not be imported.", "ImportFailed");
    }

    private ImportReferenceSnapshot preloadReferences(List<QuizImportDto> quizzes) {
        Set<String> categories = new LinkedHashSet<>();
        Set<String> tags = new LinkedHashSet<>();
        for (QuizImportDto quiz : quizzes) {
            if (quiz != null) {
                if (quiz.category() != null && !quiz.category().isBlank()) {
                    categories.add(normalizeName(quiz.category()));
                }
                if (quiz.tags() != null) {
                    quiz.tags().stream().filter(name -> name != null && !name.isBlank())
                            .map(this::normalizeName).forEach(tags::add);
                }
            }
        }
        try {
            return referenceResolutionService.preloadReferences(categories, tags);
        } catch (RuntimeException ex) {
            referenceResolutionService.clearCaches();
            // Preloading is an optimization: retain the existing per-item failure/partial-success contract.
            log.warn("Import reference preload failed; using per-item resolution ({})", ex.getClass().getSimpleName());
            return ImportReferenceSnapshot.empty();
        }
    }

    private ImportOutcome processSingle(QuizImportDto quiz,
                                        User actor,
                                        boolean hasModerationPermissions,
                                        QuizImportOptions options,
                                        DryRunCache dryRunCache) {
        validationService.validateQuiz(quiz, actor.getUsername(), options);

        Category category = resolveCategory(quiz.category(), actor.getUsername(), options, dryRunCache);
        Set<Tag> tags = resolveTags(quiz.tags(), actor.getUsername(), options, dryRunCache);

        UpsertStrategy strategy = options.strategy();
        String importContentHash = null;
        if (strategy == UpsertStrategy.UPSERT_BY_CONTENT_HASH || strategy == UpsertStrategy.SKIP_ON_DUPLICATE) {
            importContentHash = contentHashUtil.calculateImportContentHash(quiz);
        }

        return switch (strategy) {
            case CREATE_ONLY -> handleCreateOnly(quiz, actor, category, tags, options, hasModerationPermissions, importContentHash);
            case UPSERT_BY_ID -> handleUpsertById(quiz, actor, category, tags, options, hasModerationPermissions);
            case UPSERT_BY_CONTENT_HASH -> handleUpsertByContentHash(quiz, actor, category, tags, options, hasModerationPermissions, importContentHash);
            case SKIP_ON_DUPLICATE -> handleSkipOnDuplicate(quiz, actor, category, tags, options, hasModerationPermissions, importContentHash);
        };
    }

    private ImportOutcome handleCreateOnly(QuizImportDto dto,
                                           User actor,
                                           Category category,
                                           Set<Tag> tags,
                                           QuizImportOptions options,
                                           boolean hasModerationPermissions,
                                           String importContentHash) {
        validateImportedImages(dto, actor.getUsername());
        if (options.dryRun()) {
            return ImportOutcome.CREATED;
        }
        User creator = userRepository.getReferenceById(actor.getId());
        Quiz quiz = quizImportAssembler.toEntity(dto, creator, category, tags, UpsertStrategy.CREATE_ONLY);
        applyCreateRules(quiz, hasModerationPermissions);
        if (importContentHash != null) {
            quiz.setImportContentHash(importContentHash);
        }
        attachQuestions(quiz, dto, UpsertStrategy.CREATE_ONLY, actor);
        quizRepository.save(quiz);
        return ImportOutcome.CREATED;
    }

    private ImportOutcome handleUpsertById(QuizImportDto dto,
                                          User actor,
                                          Category category,
                                          Set<Tag> tags,
                                          QuizImportOptions options,
                                          boolean hasModerationPermissions) {
        if (dto.id() == null) {
            throw new ValidationException("UPSERT_BY_ID requires quiz id");
        }

        Optional<Quiz> existing = quizRepository.findByIdWithTagsAndQuestions(dto.id());
        if (existing.isPresent()) {
            Quiz quiz = existing.get();
            accessPolicy.requireOwnerOrAny(actor,
                    quiz.getCreator() != null ? quiz.getCreator().getId() : null,
                    PermissionName.QUIZ_MODERATE,
                    PermissionName.QUIZ_ADMIN);
            validateImportedImages(dto, actor.getUsername());

            var questionEdits = prepareQuestionEdits(quiz, dto.questions(), actor, !options.dryRun());
            if (options.dryRun()) return ImportOutcome.UPDATED;

            enableBatchingForQuestionUpdates(quiz, dto.questions());
            applyUpdateFields(quiz, dto, category, tags);
            applyUpdateRules(quiz, hasModerationPermissions);
            updateHashes(quiz);
            attachQuestions(quiz, dto, UpsertStrategy.UPSERT_BY_ID, actor, questionEdits);

            quizRepository.save(quiz);
            return ImportOutcome.UPDATED;
        }

        validateImportedImages(dto, actor.getUsername());
        var questionEdits = prepareQuestionEdits(null, dto.questions(), actor, !options.dryRun());
        if (options.dryRun()) {
            return ImportOutcome.CREATED;
        }

        User creator = userRepository.getReferenceById(actor.getId());
        Quiz quiz = quizImportAssembler.toEntity(dto, creator, category, tags, UpsertStrategy.UPSERT_BY_ID);
        applyCreateRules(quiz, hasModerationPermissions);
        attachQuestions(quiz, dto, UpsertStrategy.UPSERT_BY_ID, actor, questionEdits);
        quizRepository.save(quiz);
        return ImportOutcome.CREATED;
    }

    private void enableBatchingForQuestionUpdates(Quiz quiz, List<QuestionImportDto> questions) {
        if (questions == null || questions.size() < 2) {
            return;
        }
        Set<UUID> attachedIds = quiz.getQuestions().stream().map(Question::getId).collect(Collectors.toSet());
        if (!questions.stream().allMatch(question -> attachedIds.contains(question.id()))) {
            return;
        }
        Session session = entityManager.unwrap(Session.class);
        if (session.getJdbcBatchSize() == null
                && session.getSessionFactory().getSessionFactoryOptions().getJdbcBatchSize() <= 1) {
            // Keep batching through the commit flush, then restore any request-bound session.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    session.setJdbcBatchSize(null);
                }
            });
            session.setJdbcBatchSize(QUESTION_UPDATE_BATCH_SIZE);
        }
    }

    private ImportOutcome handleUpsertByContentHash(QuizImportDto dto,
                                                   User actor,
                                                   Category category,
                                                   Set<Tag> tags,
                                                   QuizImportOptions options,
                                                   boolean hasModerationPermissions,
                                                   String importContentHash) {
        if (importContentHash == null || importContentHash.isBlank()) {
            throw new ValidationException("UPSERT_BY_CONTENT_HASH requires import content hash");
        }

        validateImportedImages(dto, actor.getUsername());
        Optional<Quiz> existing = quizRepository.findByCreatorIdAndImportContentHashWithTagsAndQuestions(
                actor.getId(), importContentHash);
        if (existing.isPresent()) {
            Quiz quiz = existing.get();
            if (!options.dryRun()) {
                entityManager.lock(quiz, LockModeType.PESSIMISTIC_WRITE);
            }
            var replacement = prepareHashImport(quiz, dto.questions(), !options.dryRun());
            if (options.dryRun()) return ImportOutcome.UPDATED;
            applyUpdateFields(quiz, dto, category, tags);
            applyUpdateRules(quiz, hasModerationPermissions);
            quiz.setImportContentHash(importContentHash);
            updateHashes(quiz);
            if (replacement != null) {
                replacement.stream().filter(question -> question.getId() == null)
                        .forEach(question -> question.establishSourceOwner(actor.getId()));
                quiz.getQuestions().clear();
                quiz.getQuestions().addAll(replacement);
            }

            quizRepository.save(quiz);
            return ImportOutcome.UPDATED;
        }

        if (options.dryRun()) {
            return ImportOutcome.CREATED;
        }

        User creator = userRepository.getReferenceById(actor.getId());
        Quiz quiz = quizImportAssembler.toEntity(dto, creator, category, tags, UpsertStrategy.UPSERT_BY_CONTENT_HASH);
        applyCreateRules(quiz, hasModerationPermissions);
        quiz.setImportContentHash(importContentHash);
        attachQuestions(quiz, dto, UpsertStrategy.UPSERT_BY_CONTENT_HASH, actor);
        quizRepository.save(quiz);
        return ImportOutcome.CREATED;
    }

    private List<Question> prepareHashImport(Quiz quiz, List<QuestionImportDto> input, boolean lock) {
        if (input == null) return null;
        var incoming = input.stream().filter(Objects::nonNull)
                .map(question -> questionImportMapper.toEntity(question, UpsertStrategy.UPSERT_BY_CONTENT_HASH)).toList();
        String quizId = quiz.getId().toString();
        // Read the actual memberships and question content after locking the target quiz on writes.
        var saved = lock ? questionRepository.lockHashImportQuestions(quizId) : questionRepository.readHashImportQuestions(quizId);
        if (saved.stream().noneMatch(question -> question.getGrade() != null)) return incoming;

        var incomingKeys = incoming.stream().map(this::identity).toList();
        var incomingCounts = incomingKeys.stream().collect(Collectors.groupingBy(key -> key, Collectors.counting()));
        var savedByIdentity = saved.stream().collect(Collectors.groupingBy(this::identity));
        var byId = quiz.getQuestions().stream().collect(Collectors.toMap(Question::getId, question -> question));
        Map<ImportQuestionIdentity, Question> retain = new HashMap<>();
        for (var entry : savedByIdentity.entrySet()) {
            var matches = entry.getValue();
            if (matches.stream().noneMatch(question -> question.getGrade() != null)) continue;
            if (matches.size() != 1 || incomingCounts.getOrDefault(entry.getKey(), 0L) != 1) {
                throw new ValidationException("Cannot match a question with an exact difficulty uniquely. "
                        + "Review the saved questions and use UPSERT_BY_ID with their current IDs.");
            }
            var question = byId.get(UUID.fromString(matches.get(0).getQuestionId()));
            if (question == null) throw new ValidationException("An imported question changed before the update");
            retain.put(entry.getKey(), question);
        }
        List<Question> replacement = new ArrayList<>(incoming.size());
        for (int index = 0; index < incoming.size(); index++) {
            replacement.add(retain.getOrDefault(incomingKeys.get(index), incoming.get(index)));
        }
        return replacement;
    }

    private ImportQuestionIdentity identity(Question question) {
        return new ImportQuestionIdentity(question.getType().name(), question.getDifficulty().name(),
                question.getQuestionText(), parseQuestionContent(question.getContent()), question.getHint(),
                question.getExplanation(), question.getAttachmentUrl(),
                Objects.toString(question.getAttachmentAssetId(), null));
    }

    private ImportQuestionIdentity identity(QuestionRepository.HashImportQuestion question) {
        return new ImportQuestionIdentity(question.getQuestionType(), question.getDifficulty(),
                question.getPrompt(), parseQuestionContent(question.getContent()), question.getHint(),
                question.getExplanation(), question.getAttachmentUrl(), question.getAttachmentAssetId());
    }

    private JsonNode parseQuestionContent(String content) {
        try {
            return objectMapper.readTree(content);
        } catch (JsonProcessingException invalid) {
            throw new ValidationException("An imported question has unavailable content");
        }
    }

    private record ImportQuestionIdentity(String type, String difficulty, String prompt, JsonNode content,
                                          String hint, String explanation, String attachmentUrl, String attachmentAssetId) { }

    private ImportOutcome handleSkipOnDuplicate(QuizImportDto dto,
                                               User actor,
                                               Category category,
                                               Set<Tag> tags,
                                               QuizImportOptions options,
                                               boolean hasModerationPermissions,
                                               String importContentHash) {
        if (dto.id() != null && quizRepository.existsById(dto.id())) {
            return ImportOutcome.SKIPPED;
        }
        if (importContentHash == null || importContentHash.isBlank()) {
            importContentHash = contentHashUtil.calculateImportContentHash(dto);
        }
        Optional<Quiz> existing = quizRepository.findByCreatorIdAndImportContentHashWithTagsAndQuestions(
                actor.getId(), importContentHash);
        if (existing.isPresent()) {
            return ImportOutcome.SKIPPED;
        }

        validateImportedImages(dto, actor.getUsername());
        if (options.dryRun()) {
            return ImportOutcome.CREATED;
        }

        User creator = userRepository.getReferenceById(actor.getId());
        Quiz quiz = quizImportAssembler.toEntity(dto, creator, category, tags, UpsertStrategy.SKIP_ON_DUPLICATE);
        applyCreateRules(quiz, hasModerationPermissions);
        quiz.setImportContentHash(importContentHash);
        attachQuestions(quiz, dto, UpsertStrategy.SKIP_ON_DUPLICATE, actor);
        quizRepository.save(quiz);
        return ImportOutcome.CREATED;
    }

    private void validateImportedImages(QuizImportDto dto, String username) {
        Set<UUID> ids = new HashSet<>();
        if (dto.questions() != null) {
            for (var question : dto.questions()) {
                if (question.attachment() != null && question.attachment().assetId() != null)
                    ids.add(question.attachment().assetId());
                collectImageIds(question.content(), ids);
            }
        }
        // Exported IDs are selection requests, never evidence of a prior authorized binding.
        // This SQL-only check holds asset locks through the entire per-quiz import transaction.
        if (!ids.isEmpty()) retainedImages.validateNewSelections(ids, username);
    }

    private static void collectImageIds(JsonNode node, Set<UUID> ids) {
        if (node == null) return;
        if (node.isObject() && node.path("media").hasNonNull("assetId")) {
            try { ids.add(UUID.fromString(node.path("media").path("assetId").asText())); }
            catch (IllegalArgumentException invalid) { throw new ValidationException("Invalid media asset identifier"); }
        }
        if (node.isContainerNode()) node.elements().forEachRemaining(child -> collectImageIds(child, ids));
    }

    private void attachQuestions(Quiz quiz, QuizImportDto dto, UpsertStrategy strategy, User actor) {
        attachQuestions(quiz, dto, strategy, actor, new QuestionEdits(Map.of(), Map.of()));
    }

    private QuestionEdits prepareQuestionEdits(Quiz quiz, List<QuestionImportDto> questions, User actor, boolean lock) {
        var existing = findQuestionsForImport(quiz, questions);
        if (existing.isEmpty()) {
            if (lock && quiz != null) entityManager.lock(quiz, LockModeType.PESSIMISTIC_WRITE);
            return new QuestionEdits(Map.of(), Map.of());
        }
        var ids = existing.keySet();
        var initialLinks = readQuizLinks(ids, false);
        var quizzes = readQuizScope(quiz, initialLinks, lock);
        var states = readQuestionStates(ids, lock);
        // Recheck links with a current read after locking the sources. A newly linked quiz
        // is outside the locked scope, so abort this item instead of taking a late quiz lock.
        if (lock && !initialLinks.equals(readQuizLinks(ids, true))) {
            throw new ConcurrencyFailureException("Question links changed during quiz import");
        }
        validateQuestionOwners(states, initialLinks, quizzes, actor);
        for (var input : questions) {
            var state = states.get(input.id());
            var level = state == null ? null : level(state);
            if (level != null && level.conflictsWithLegacyEdit(input.difficulty())) {
                throw new ValidationException("Use difficultyLevel to change an exact difficulty grade");
            }
        }
        return new QuestionEdits(existing, states);
    }

    private Map<UUID, Question> findQuestionsForImport(Quiz quiz, List<QuestionImportDto> questions) {
        if (questions == null || questions.isEmpty()) return Map.of();
        var requested = questions.stream().filter(Objects::nonNull).map(QuestionImportDto::id)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, Question> existing = new HashMap<>();
        // Existing quiz loads already fetched its questions.
        if (quiz != null) {
            for (var question : quiz.getQuestions()) {
                if (requested.remove(question.getId())) existing.put(question.getId(), question);
            }
        }
        if (!requested.isEmpty()) {
            for (var question : questionRepository.findAllById(requested)) {
                existing.put(question.getId(), question);
            }
        }
        return existing;
    }

    private record QuestionEdits(Map<UUID, Question> existing, Map<UUID, QuestionRepository.ImportState> states) { }

    private record QuizLink(UUID questionId, UUID quizId) { }

    private Set<QuizLink> readQuizLinks(Set<UUID> questions, boolean lock) {
        Set<QuizLink> links = new HashSet<>();
        for (var ids : idBatches(questions)) {
            var rows = lock ? questionRepository.lockImportQuizLinks(ids) : questionRepository.readImportQuizLinks(ids);
            for (var row : rows) links.add(new QuizLink(UUID.fromString(row.getQuestionId()), UUID.fromString(row.getQuizId())));
        }
        return links;
    }

    private Map<UUID, QuizRepository.ImportScope> readQuizScope(Quiz target, Set<QuizLink> links, boolean lock) {
        var quizIds = links.stream().map(QuizLink::quizId).collect(Collectors.toSet());
        if (target != null) quizIds.add(target.getId());

        Map<UUID, QuizRepository.ImportScope> scope = new HashMap<>();
        // Acquire the target and all known linked quiz rows in the same primary-key order.
        for (var ids : idBatches(quizIds)) {
            var rows = lock ? quizRepository.lockImportScope(ids) : quizRepository.readImportScope(ids);
            for (var row : rows) scope.put(UUID.fromString(row.getQuizId()), row);
        }
        if (scope.size() != quizIds.size()) {
            throw new ConcurrencyFailureException("Quiz scope changed during import");
        }
        if (lock && target != null) {
            var current = scope.get(target.getId());
            if (current.getDeleted() || !Objects.equals(current.getVersion(), target.getVersion())) {
                throw new ConcurrencyFailureException("Target quiz changed during import");
            }
        }
        return scope;
    }

    private void attachQuestions(Quiz quiz, QuizImportDto dto, UpsertStrategy strategy, User actor, QuestionEdits edits) {
        if (dto.questions() == null) {
            return;
        }
        Set<Question> mapped = new HashSet<>();
        for (QuestionImportDto questionDto : dto.questions()) {
            if (questionDto == null) {
                continue;
            }
            Question mappedQuestion = questionImportMapper.toEntity(questionDto, strategy);
            Question existing = questionDto.id() == null ? null : edits.existing().get(questionDto.id());
            if (existing != null) {
                applyQuestionUpdate(existing, mappedQuestion, edits.states().get(existing.getId()));
                mapped.add(existing);
                continue;
            }
            mappedQuestion.establishSourceOwner(actor.getId());
            mapped.add(mappedQuestion);
        }

        quiz.getQuestions().clear();
        quiz.getQuestions().addAll(mapped);
    }

    private Map<UUID, QuestionRepository.ImportState> readQuestionStates(Set<UUID> ids, boolean lock) {
        Map<UUID, QuestionRepository.ImportState> states = new HashMap<>();
        for (var keys : idBatches(ids)) {
            var rows = lock ? questionRepository.lockImportState(keys) : questionRepository.readImportState(keys);
            for (var row : rows) states.put(UUID.fromString(row.getQuestionId()), row);
        }
        if (states.size() != ids.size()) throw new ValidationException("An imported question changed before the update");
        return states;
    }

    private void validateQuestionOwners(Map<UUID, QuestionRepository.ImportState> states, Set<QuizLink> links,
                                        Map<UUID, QuizRepository.ImportScope> quizzes, User actor) {
        if (accessPolicy.hasAny(actor, PermissionName.QUIZ_MODERATE, PermissionName.QUESTION_ADMIN)) return;
        String actorId = actor.getId().toString();
        Set<UUID> attached = new HashSet<>();
        for (var link : links) {
            var quiz = quizzes.get(link.quizId());
            if (quiz.getDeleted()) continue;
            if (!actorId.equals(quiz.getOwnerId())) throw questionOutsideImportScope();
            attached.add(link.questionId());
        }
        for (var entry : states.entrySet()) {
            if (!attached.contains(entry.getKey()) && !actorId.equals(entry.getValue().getConfirmedOwner())) {
                throw questionOutsideImportScope();
            }
        }
    }

    private static ForbiddenException questionOutsideImportScope() {
        return new ForbiddenException("An imported question is outside the caller's authoring scope");
    }

    private static List<List<byte[]>> idBatches(Set<UUID> ids) {
        var sorted = ids.stream().sorted(java.util.Comparator.comparing(UUID::toString)).toList();
        List<List<byte[]>> batches = new ArrayList<>();
        for (int start = 0; start < sorted.size(); start += IMPORT_LOCK_BATCH_SIZE) {
            batches.add(sorted.subList(start, Math.min(start + IMPORT_LOCK_BATCH_SIZE, sorted.size())).stream()
                    .map(id -> ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
                            .putLong(id.getLeastSignificantBits()).array()).toList());
        }
        return batches;
    }

    private static DifficultyLevel level(QuestionRepository.ImportState state) {
        return DifficultyLevel.stored(Difficulty.valueOf(state.getDifficulty()), state.getScaleVersion(), state.getGrade());
    }

    private void applyQuestionUpdate(Question target, Question source, QuestionRepository.ImportState state) {
        var level = level(state);
        // The managed entity may predate this lock. Use the current persisted metadata.
        if (level == null) target.setDifficulty(Difficulty.valueOf(state.getDifficulty()));
        else target.recordDifficulty(level);
        target.applyLegacyDifficulty(source.getDifficulty());
        target.setType(source.getType());
        target.setQuestionText(source.getQuestionText());
        target.setContent(source.getContent());
        target.setHint(source.getHint());
        target.setExplanation(source.getExplanation());
        target.setAttachmentAssetId(source.getAttachmentAssetId());
        target.setAttachmentUrl(source.getAttachmentUrl());
    }

    private void applyUpdateFields(Quiz quiz, QuizImportDto dto, Category category, Set<Tag> tags) {
        if (dto.title() != null) {
            quiz.setTitle(dto.title());
        }
        if (dto.description() != null) {
            quiz.setDescription(dto.description());
        }
        if (dto.visibility() != null) {
            quiz.setVisibility(dto.visibility());
        }
        if (dto.difficulty() != null) {
            quiz.setDifficulty(dto.difficulty());
        }
        if (dto.estimatedTime() != null) {
            quiz.setEstimatedTime(dto.estimatedTime());
        }
        if (category != null) {
            quiz.setCategory(category);
        }
        if (tags != null) {
            quiz.setTags(tags);
        }
    }

    private void applyCreateRules(Quiz quiz, boolean hasModerationPermissions) {
        if (!hasModerationPermissions) {
            quiz.setVisibility(Visibility.PRIVATE);
            quiz.setStatus(QuizStatus.DRAFT);
            return;
        }
        if (quiz.getVisibility() == Visibility.PUBLIC) {
            quiz.setStatus(QuizStatus.PUBLISHED);
        } else if (quiz.getStatus() == null) {
            quiz.setStatus(QuizStatus.DRAFT);
        }
    }

    private void applyUpdateRules(Quiz quiz, boolean hasModerationPermissions) {
        if (!hasModerationPermissions && quiz.getVisibility() == Visibility.PUBLIC) {
            quiz.setVisibility(Visibility.PRIVATE);
        }
        if (quiz.getStatus() == QuizStatus.PENDING_REVIEW) {
            quiz.setStatus(QuizStatus.DRAFT);
        }
        if (hasModerationPermissions && quiz.getVisibility() == Visibility.PUBLIC) {
            quiz.setStatus(QuizStatus.PUBLISHED);
        }
    }

    private void updateHashes(Quiz quiz) {
        String beforeContentHash = quiz.getContentHash();
        var dto = quizMapper.toDto(quiz);
        String newContentHash = quizHashCalculator.calculateContentHash(dto);
        String newPresentationHash = quizHashCalculator.calculatePresentationHash(dto);
        quiz.setContentHash(newContentHash);
        quiz.setPresentationHash(newPresentationHash);

        if (beforeContentHash != null
                && quiz.getStatus() == QuizStatus.PUBLISHED
                && !beforeContentHash.equalsIgnoreCase(newContentHash)) {
            quiz.setStatus(QuizStatus.PENDING_REVIEW);
            quiz.setReviewedAt(null);
            quiz.setReviewedBy(null);
            quiz.setRejectionReason(null);
        }
    }

    private Category resolveCategory(String categoryName,
                                     String username,
                                     QuizImportOptions options,
                                     DryRunCache dryRunCache) {
        Category resolved;
        if (options.dryRun()) {
            resolved = resolveCategoryDryRun(categoryName, options.autoCreateCategory(), dryRunCache);
        } else {
            resolved = referenceResolutionService.resolveCategory(categoryName, options.autoCreateCategory(), username);
        }
        if (resolved != null) {
            return resolved;
        }
        return defaultCategory();
    }

    private Set<Tag> resolveTags(List<String> tagNames,
                                 String username,
                                 QuizImportOptions options,
                                 DryRunCache dryRunCache) {
        if (options.dryRun()) {
            return resolveTagsDryRun(tagNames, options.autoCreateTags(), dryRunCache);
        }
        Set<Tag> resolved = referenceResolutionService.resolveTags(tagNames, options.autoCreateTags(), username);
        // Quiz.tags cascades persist/merge. References loaded in another transaction are detached;
        // use current-transaction proxies by id, without selecting each tag again.
        return resolved.stream().map(tag -> tagRepository.getReferenceById(tag.getId()))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Category resolveCategoryDryRun(String categoryName, boolean autoCreate, DryRunCache cache) {
        if (categoryName == null || categoryName.isBlank()) {
            return null;
        }
        String trimmed = categoryName.trim();
        String normalized = normalizeName(trimmed);
        Category cached = cache.categories.get(normalized);
        if (cached != null) {
            return cached;
        }
        Category resolved = categoryRepository.findByNameIgnoreCase(trimmed)
                .orElseGet(() -> {
                    if (!autoCreate) {
                        throw new ResourceNotFoundException("Category " + trimmed + " not found");
                    }
                    Category created = new Category();
                    created.setName(trimmed);
                    created.setDescription(DEFAULT_CATEGORY_DESCRIPTION);
                    return created;
                });
        cache.categories.put(normalized, resolved);
        return resolved;
    }

    private Set<Tag> resolveTagsDryRun(List<String> tagNames, boolean autoCreate, DryRunCache cache) {
        if (tagNames == null || tagNames.isEmpty()) {
            return new LinkedHashSet<>();
        }
        LinkedHashSet<Tag> resolved = new LinkedHashSet<>();
        LinkedHashSet<String> unresolved = new LinkedHashSet<>();
        Map<String, String> normalizedToOriginal = new HashMap<>();

        for (String tagName : tagNames) {
            if (tagName == null || tagName.isBlank()) {
                continue;
            }
            String trimmed = tagName.trim();
            String normalized = normalizeName(trimmed);

            Tag cached = cache.tags.get(normalized);
            if (cached != null) {
                resolved.add(cached);
                continue;
            }

            unresolved.add(normalized);
            normalizedToOriginal.putIfAbsent(normalized, trimmed);
        }

        if (!unresolved.isEmpty()) {
            List<Tag> existing = tagRepository.findByNameInIgnoreCase(new ArrayList<>(unresolved));
            for (Tag tag : existing) {
                String normalized = normalizeName(tag.getName());
                cache.tags.put(normalized, tag);
                resolved.add(tag);
            }
            unresolved.removeIf(cache.tags::containsKey);
        }

        if (!unresolved.isEmpty()) {
            if (!autoCreate) {
                throw new ResourceNotFoundException("Tag(s) not found: " + String.join(", ",
                        originalNames(unresolved, normalizedToOriginal)));
            }
            for (String normalized : unresolved) {
                String name = normalizedToOriginal.getOrDefault(normalized, normalized);
                Tag tag = new Tag();
                tag.setName(name);
                cache.tags.put(normalized, tag);
                resolved.add(tag);
            }
        }

        return resolved;
    }

    private Category defaultCategory() {
        UUID defaultCategoryId = quizDefaultsProperties.getDefaultCategoryId();
        return categoryRepository.findById(defaultCategoryId)
                .orElseThrow(() -> new ResourceNotFoundException("Default category " + defaultCategoryId + " not found"));
    }

    private User resolveUser(String username) {
        return userRepository.findByUsernameWithRolesAndPermissions(username)
                .or(() -> userRepository.findByEmailWithRolesAndPermissions(username))
                .orElseThrow(() -> new ResourceNotFoundException("User " + username + " not found"));
    }

    private String normalizeName(String value) {
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private List<String> originalNames(Set<String> normalized, Map<String, String> normalizedToOriginal) {
        List<String> names = new ArrayList<>();
        for (String name : normalized) {
            names.add(normalizedToOriginal.getOrDefault(name, name));
        }
        return names;
    }

    private enum ImportOutcome {
        CREATED,
        UPDATED,
        SKIPPED
    }

    private static final class DryRunCache {
        private final Map<String, Category> categories = new HashMap<>();
        private final Map<String, Tag> tags = new HashMap<>();

        private DryRunCache(ImportReferenceSnapshot references) {
            categories.putAll(references.categories());
            tags.putAll(references.tags());
        }
    }
}
