package uk.gegc.quizmaker.features.quiz.infra.repository;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import uk.gegc.quizmaker.features.learning.application.LearningPublicationItems;
import uk.gegc.quizmaker.features.learning.domain.model.LearningSession;
import uk.gegc.quizmaker.features.learning.domain.model.LearningFormException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractResolutionException;
import uk.gegc.quizmaker.features.question.domain.model.contract.ContractVersion;
import uk.gegc.quizmaker.features.question.domain.model.contract.QuestionContractBinding;
import uk.gegc.quizmaker.shared.exception.SafeDataAccess;
import uk.gegc.quizmaker.shared.util.PrivateSqlText;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.DifficultyLevel;
import uk.gegc.quizmaker.features.question.infra.mapping.JdbcDifficultyLevel;
import uk.gegc.quizmaker.features.question.infra.mapping.JdbcTopicIds;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizPublication.AuthorQuestion;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraphValidator;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionIntegrityException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionStructure;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizRevisionRepository;
import uk.gegc.quizmaker.features.quiz.domain.repository.ScenarioExecutionSource;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static uk.gegc.quizmaker.features.quiz.infra.repository.JdbcScenarioGraphs.requireIdentical;

@Repository
@Transactional
public class JdbcQuizRevisionRepository implements QuizRevisionRepository, LearningPublicationItems, ScenarioExecutionSource {
    // SQL parameter batching only; this does not limit the size of a published quiz.
    static final int SQL_BATCH = 500;
    private static final String INSERT_LEGACY_QUESTION = """
            INSERT INTO question_revisions
            (id, question_id, schema_version, question_type, difficulty, question_text, content,
             hint, explanation, attachment_url, attachment_asset_id, created_at)
            VALUES (:id, :questionId, :version, :type, :difficulty, :text, :content,
                    :hint, :explanation, :url, :assetId, :created)
            """;
    private static final String VERSIONED_QUESTION = """
            INSERT INTO question_revisions
            (id, question_id, schema_version, question_type, difficulty, difficulty_scale_version, difficulty_grade, question_text, content,
             hint, explanation, attachment_url, attachment_asset_id, created_at%s)
            VALUES (:id, :questionId, :version, :type, :difficulty, :difficultyScale, :difficultyGrade, :text, :content,
                    :hint, :explanation, :url, :assetId, :created%s)
            """;
    private static final String INSERT_QUESTION = VERSIONED_QUESTION.formatted("", "");
    private static final String INSERT_TOPIC_QUESTION = VERSIONED_QUESTION.formatted(", topic_ids_v1", ", :topics");
    // Leave room for JDBC escaping and large question payloads in the wire packet.
    private static final long SCENARIO_QUESTION_BATCH_BYTES = 1024L * 1024;
    private static final String SCENARIO_QUESTION_ROW = """
            JSON_ARRAY(HEX(:id%1$d), HEX(:questionId%1$d), :version%1$d, :type%1$d, :difficulty%1$d,
                :text%1$d, :content%1$d, :hint%1$d, :explanation%1$d, :url%1$d, HEX(:assetId%1$d), :created%1$d,
                :difficultyScale%1$d, :difficultyGrade%1$d, :topics%1$d)
            """;
    private static final String INSERT_SCENARIO_ITEM = """
            INSERT INTO quiz_revision_items
                (id,quiz_revision_id,question_revision_id,authored_position,scenario_content_evidence)
            VALUES (:item,:revision,:id,:position,UNHEX(SHA2(CONCAT(
                COALESCE(:storedEvidence,scenario_question_evidence(:questionId,:version,:type,:difficulty,
                    :text,:content,:hint,:explanation,:url,:assetId,:created)),
                :options
            ),256)))
            """;
    private final NamedParameterJdbcTemplate jdbc;
    private final JdbcRevisionSections sections;
    private final JdbcRevisionCases cases;
    private final JdbcScenarioGraphs scenarioGraphs;

    public JdbcQuizRevisionRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.sections = new JdbcRevisionSections(jdbc);
        this.cases = new JdbcRevisionCases(jdbc);
        this.scenarioGraphs = new JdbcScenarioGraphs(jdbc);
    }

    @Override
    public void insert(QuizRevision revision) {
        Objects.requireNonNull(revision, "revision must not be null");
        try {
            if (revision.scenarioGraph() == null) {
                insertAggregate(revision);
            } else if (publishScenario(revision).replayed()) {
                throw new RevisionIntegrityException(RevisionIntegrityException.Reason.IDENTITY_CONFLICT);
            }
        } catch (DataAccessException failure) {
            if (revision.structured()) throw SafeDataAccess.sanitize(failure);
            throw failure;
        }
    }

    @Override
    public ScenarioPublication publishScenario(QuizRevision revision) {
        if (revision == null || revision.scenarioGraph() == null)
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_CONTENT);
        try {
            var publication = scenarioGraphs.lockPublication(revision.id());
            // Only first publication creates graph authority. Exact replay preserves old snapshots.
            if (!publication.published()) ScenarioGraphValidator.validateForPublication(revision);
            byte[] fingerprint = ScenarioReplayFingerprint.of(revision);
            if (publication.published()) {
                if (publication.fingerprint() == null) {
                    adoptLegacyScenarioReplay(revision, fingerprint);
                } else {
                    requireIdentical(MessageDigest.isEqual(publication.fingerprint(), fingerprint));
                }
                return new ScenarioPublication(revision, true);
            }
            // A collision on the quiz revision itself is permanent. Other SQL failures retain
            // their persistence category, including failures while inserting question options.
            try {
                insertRoot(revision);
            } catch (DuplicateKeyException failure) {
                throw new RevisionIntegrityException(RevisionIntegrityException.Reason.IDENTITY_CONFLICT);
            }
            storeScenarioQuestions(revision);
            insertMembership(revision);
            scenarioGraphs.recordPublication(revision.id(), fingerprint);
            return new ScenarioPublication(revision, false);
        } catch (RevisionIntegrityException failure) {
            throw failure;
        } catch (IllegalArgumentException failure) {
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private void insertAggregate(QuizRevision revision) {
        var questions = questions(revision);
        var existing = readQuestions(new ArrayList<>(questions.keySet()));
        List<QuestionRevision> additions = new ArrayList<>();
        questions.forEach((id, question) -> {
            if (!existing.containsKey(id)) additions.add(question);
            else if (!existing.get(id).equals(question))
                throw new RevisionIntegrityException(RevisionIntegrityException.Reason.IDENTITY_CONFLICT);
        });
        if (revision.schemaVersion() == 3) {
            insertOptions(insertSharedCaseQuestions(additions));
        } else {
            batch(questionInsert(additions), additions.stream().map(this::questionParameters).toList());
            insertOptions(additions);
        }
        insertRoot(revision);
        insertMembership(revision);
    }

    private List<QuestionRevision> insertSharedCaseQuestions(List<QuestionRevision> additions) {
        var ordered = orderedQuestions(additions);
        var inserted = new ArrayList<QuestionRevision>();
        for (int start = 0; start < ordered.size(); start += SQL_BATCH) {
            var batch = ordered.subList(start, Math.min(ordered.size(), start + SQL_BATCH));
            inserted.addAll(JdbcImmutableRevisionRows.insert(jdbc, questionInsert(batch), batch, this::questionParameters,
                    duplicates -> {
                        var saved = readQuestions(duplicates.stream().map(QuestionRevision::id).toList(), true);
                        for (var question : duplicates) {
                            if (!question.equals(saved.get(question.id()))) {
                                throw new RevisionIntegrityException(RevisionIntegrityException.Reason.IDENTITY_CONFLICT);
                            }
                        }
                    }));
        }
        return inserted;
    }

    private static String questionInsert(List<QuestionRevision> questions) {
        if (questions.stream().anyMatch(question -> !question.topicIds().isEmpty())) return INSERT_TOPIC_QUESTION;
        return questions.stream().anyMatch(question -> question.difficultyLevel() != null)
                ? INSERT_QUESTION : INSERT_LEGACY_QUESTION;
    }

    private static Map<UUID, QuestionRevision> questions(QuizRevision revision) {
        Map<UUID, QuestionRevision> questions = new LinkedHashMap<>();
        revision.items().forEach(item -> questions.put(item.question().id(), item.question()));
        return questions;
    }

    private void insertOptions(List<QuestionRevision> additions) {
        List<MapSqlParameterSource> options = new ArrayList<>();
        additions.forEach(question -> question.options().forEach(option -> options.add(new MapSqlParameterSource()
                .addValue("id", bytes(option.id())).addValue("questionId", bytes(question.id()))
                .addValue("key", PrivateSqlText.of(option.sourceKey())).addValue("position", option.authoredPosition()))));
        batch("""
                INSERT INTO question_option_revisions (id, question_revision_id, source_key, authored_position)
                VALUES (:id, :questionId, :key, :position)
                """, options);
    }

    private void insertRoot(QuizRevision revision) {
        // Flat writes retain their v1 SQL shape; structured writes explicitly declare sealed slots.
        String sectionColumn = revision.structured() ? ", section_count" : "";
        String sectionValue = revision.structured() ? ", :sectionCount" : "";
        String caseColumn = revision.schemaVersion() == 3 ? ", case_count" : "";
        String caseValue = revision.schemaVersion() == 3 ? ", :caseCount" : "";
        jdbc.update("INSERT INTO quiz_revisions (id, quiz_id, owner_id, schema_version, title, description, created_at"
                + sectionColumn + caseColumn + ") VALUES (:id, :quizId, :ownerId, :version, :title, :description, :created"
                + sectionValue + caseValue + ")", new MapSqlParameterSource().addValue("id", bytes(revision.id()))
                .addValue("quizId", bytes(revision.quizId())).addValue("ownerId", bytes(revision.ownerId()))
                .addValue("version", revision.schemaVersion()).addValue("title", PrivateSqlText.of(revision.title()))
                .addValue("description", PrivateSqlText.of(revision.description()))
                .addValue("created", Timestamp.from(revision.createdAt())).addValue("sectionCount", revision.sections().size())
                .addValue("caseCount", revision.caseBlocks().size()));
    }

    private void insertMembership(QuizRevision revision) {
        if (revision.scenarioGraph() == null) {
            batch("""
                    INSERT INTO quiz_revision_items (id,quiz_revision_id,question_revision_id,authored_position)
                    VALUES (:id,:quizId,:questionId,:position)
                    """, revision.items().stream().map(item -> new MapSqlParameterSource()
                    .addValue("id", bytes(item.id())).addValue("quizId", bytes(revision.id()))
                    .addValue("questionId", bytes(item.question().id()))
                    .addValue("position", item.authoredPosition())).toList());
        } else {
            scenarioGraphs.begin(revision);
            insertScenarioItems(revision);
        }
        sections.insert(revision);
        cases.insert(revision);
        scenarioGraphs.insertAndSeal(revision);
    }

    private void adoptLegacyScenarioReplay(QuizRevision revision, byte[] fingerprint) {
        // These graphs were sealed before replay fingerprints were introduced. Read their
        // immutable rows through MVCC while holding only this revision's publication key.
        var stored = read(revision.ownerId(), List.of(revision.id()), false);
        requireIdentical(stored.size() == 1);

        var keys = jdbc.query("""
                SELECT DISTINCT k.question_revision_id,k.option_count,k.stored_option_count
                FROM quiz_revision_items i LEFT JOIN quiz_scenario_question_keys k
                    ON k.question_revision_id=i.question_revision_id
                WHERE i.quiz_revision_id=:revision
                """, Map.of("revision", bytes(revision.id())), (row, index) ->
                new ScenarioQuestionKey(uuid(row, "question_revision_id"),
                        row.getObject("option_count", Integer.class), row.getInt("stored_option_count")));
        var questions = questions(stored.get(0));
        if (keys.size() != questions.size() || keys.stream().anyMatch(key ->
                key.id() == null || key.sealedCount() == null || key.sealedCount() != key.storedCount()
                        || key.storedCount() != questions.get(key.id()).options().size())) {
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        }
        requireIdentical(stored.get(0).equals(revision));
        scenarioGraphs.recordPublication(revision.id(), fingerprint);
    }

    private void storeScenarioQuestions(QuizRevision revision) {
        var ordered = orderedQuestions(questions(revision).values());
        var writes = insertMissingScenarioQuestions(revision.id(), ordered);
        var additions = ordered.stream().filter(question -> writes.inserted().contains(question.id())).toList();
        insertOptions(additions);
        batch("""
                UPDATE quiz_scenario_question_keys SET evidence_ready=TRUE
                WHERE question_revision_id=:id AND NOT evidence_ready
                """, writes.pendingEvidence().stream().sorted(Comparator.comparing(UUID::toString))
                .map(id -> new MapSqlParameterSource("id", bytes(id))).toList());
    }

    private static List<QuestionRevision> orderedQuestions(Collection<QuestionRevision> questions) {
        return questions.stream().sorted(Comparator.comparing(question -> question.id().toString())).toList();
    }

    private ScenarioQuestionWrites insertMissingScenarioQuestions(UUID revisionId, List<QuestionRevision> ordered) {
        var inserted = new HashSet<UUID>();
        var pendingEvidence = new HashSet<UUID>();
        for (int start = 0; start < ordered.size(); start += SQL_BATCH) {
            var part = ordered.subList(start, Math.min(start + SQL_BATCH, ordered.size()));
            var ids = part.stream().map(QuestionRevision::id).toList();
            // Also verify a stored extension when the caller supplied a plain question.
            // A conflicting insert after this snapshot is observed by the batch's current read.
            var metadata = new HashSet<UUID>();
            var visible = new HashSet<UUID>();
            jdbc.query("""
                    SELECT q.id,k.evidence_ready,
                           (q.topic_ids_v1 IS NOT NULL OR q.difficulty_grade IS NOT NULL) AS has_metadata
                    FROM question_revisions q
                    LEFT JOIN quiz_scenario_question_keys k ON k.question_revision_id=q.id
                    WHERE q.id IN (:ids)
                    """, Map.of("ids", binaryIds(ids)), row -> {
                var id = uuid(row, "id");
                visible.add(id);
                if (row.getBoolean("has_metadata")) metadata.add(id);
                if (Boolean.FALSE.equals(row.getObject("evidence_ready", Boolean.class))) pendingEvidence.add(id);
            });
            var candidates = part.stream().filter(question -> !visible.contains(question.id())).toList();
            insertScenarioQuestionBatches(revisionId, candidates, inserted, metadata);
            verifyScenarioMetadata(part, metadata);
        }
        pendingEvidence.addAll(inserted);
        return new ScenarioQuestionWrites(inserted, pendingEvidence);
    }

    private void verifyScenarioMetadata(List<QuestionRevision> candidates, Set<UUID> stored) {
        var versioned = candidates.stream()
                .filter(question -> stored.contains(question.id()) || question.difficultyLevel() != null
                        || !question.topicIds().isEmpty())
                .collect(java.util.stream.Collectors.toMap(QuestionRevision::id, question -> question));
        if (versioned.isEmpty()) return;
        var checked = jdbc.query("""
                SELECT id,difficulty,difficulty_scale_version,difficulty_grade,topic_ids_v1 FROM question_revisions
                WHERE id IN (:ids) ORDER BY id FOR SHARE
                """, Map.of("ids", binaryIds(List.copyOf(versioned.keySet()))), (row, index) -> {
            var question = versioned.get(uuid(row, "id"));
            var level = DifficultyLevel.stored(Difficulty.valueOf(row.getString("difficulty")),
                    row.getString("difficulty_scale_version"), row.getObject("difficulty_grade", Integer.class));
            return Objects.equals(question.difficultyLevel(), level) && question.topicIds().equals(JdbcTopicIds.read(row));
        });
        requireIdentical(checked.size() == versioned.size() && checked.stream().allMatch(Boolean::booleanValue));
    }

    private void insertScenarioQuestionBatches(UUID revisionId, List<QuestionRevision> candidates,
                                               Set<UUID> inserted, Set<UUID> metadata) {
        int start = 0;
        long bytesInBatch = 0;
        for (int index = 0; index < candidates.size(); index++) {
            var question = candidates.get(index);
            long rowBytes = 512 + 80L * question.topicIds().size()
                    + 4 * Stream.of(question.questionText(), question.content(), question.hint(),
                    question.explanation(), question.attachmentUrl()).filter(Objects::nonNull).mapToLong(String::length).sum();
            if (index > start && bytesInBatch + rowBytes > SCENARIO_QUESTION_BATCH_BYTES) {
                insertScenarioQuestionBatch(revisionId, candidates.subList(start, index), inserted, metadata);
                start = index;
                bytesInBatch = 0;
            }
            bytesInBatch += rowBytes;
        }
        if (start < candidates.size()) {
            insertScenarioQuestionBatch(revisionId, candidates.subList(start, candidates.size()), inserted, metadata);
        }
    }

    private void insertScenarioQuestionBatch(UUID revisionId, List<QuestionRevision> candidates,
                                              Set<UUID> inserted, Set<UUID> metadata) {
        var statement = new StringJoiner(", ", "CALL scenario_insert_questions_with_topics(:scenario, JSON_ARRAY(", "))");
        var parameters = new MapSqlParameterSource("scenario", bytes(revisionId));
        // Keep the normal bindings for timestamps and private text. MySQL packages
        // the rows and reports which inserts it actually made in this transaction.
        for (int index = 0; index < candidates.size(); index++) {
            int suffix = index;
            statement.add(SCENARIO_QUESTION_ROW.formatted(suffix));
            questionParameters(candidates.get(index)).getValues()
                    .forEach((name, value) -> parameters.addValue(name + suffix, value));
        }
        var checked = jdbc.query(statement.toString(), parameters, (row, index) -> {
            var id = uuid(row, "id");
            if (row.getBoolean("was_inserted")) inserted.add(id);
            if (row.getBoolean("has_metadata")) metadata.add(id);
            return id;
        });
        requireIdentical(checked.size() == candidates.size());
    }

    private void insertScenarioItems(QuizRevision revision) {
        var parameters = revision.items().stream().map(item -> questionParameters(item.question())
                .addValue("item", bytes(item.id()))
                .addValue("revision", bytes(revision.id()))
                .addValue("position", item.authoredPosition())
                .addValue("options", optionEvidence(item.question().options()))
                .addValue("storedEvidence", null)).toList();
        for (int start = 0; start < parameters.size(); start += SQL_BATCH) {
            int end = Math.min(start + SQL_BATCH, parameters.size());
            try {
                batch(INSERT_SCENARIO_ITEM, parameters.subList(start, end));
            } catch (DataIntegrityViolationException failure) {
                if (!questionEvidenceMismatch(failure)) throw failure;
                retryScenarioItems(revision, start, end, parameters);
            }
        }
    }

    private void retryScenarioItems(QuizRevision revision, int start, int end, List<MapSqlParameterSource> parameters) {
        var items = revision.items().subList(start, end);
        // JDBC may have retained successful statements. This transaction's own items
        // are visible even when its snapshot predates other committed questions.
        var written = new HashSet<>(jdbc.query("""
                SELECT id FROM quiz_revision_items WHERE quiz_revision_id=:revision AND id IN (:ids)
                """, Map.of("revision", bytes(revision.id()), "ids", binaryIds(items.stream().map(QuizRevision.Item::id).toList())),
                (row, index) -> uuid(row, "id")));
        var ids = items.stream().filter(item -> !written.contains(item.id()))
                .map(item -> item.question().id()).distinct().toList();
        if (ids.isEmpty()) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);

        var stored = new HashMap<UUID, StoredScenarioQuestion>();
        jdbc.query("""
                SELECT q.*,k.content_evidence,k.question_evidence AS stored_evidence
                FROM question_revisions q LEFT JOIN quiz_scenario_question_keys k ON k.question_revision_id=q.id
                WHERE q.id IN (:ids)
                """, Map.of("ids", binaryIds(ids)), (row, index) ->
                new StoredScenarioQuestion(question(row), row.getBytes("stored_evidence"), row.getBytes("content_evidence") != null))
                .forEach(row -> stored.put(row.question().id(), row));

        var pending = new ArrayList<MapSqlParameterSource>();
        for (int index = start; index < end; index++) {
            var item = revision.items().get(index);
            if (written.contains(item.id())) continue;
            var requested = item.question();
            var snapshot = stored.get(requested.id());
            var parameter = parameters.get(index);
            if (snapshot != null && snapshot.valid() && withOptions(snapshot.question(), requested.options()).equals(requested)) {
                // The snapshot pairs the parsed question with its recorded proof.
                // The foreign key verifies that proof and the requested options against the current row.
                parameter.addValue("storedEvidence", snapshot.evidence());
            }
            pending.add(parameter);
        }
        try {
            batch(INSERT_SCENARIO_ITEM, pending);
        } catch (DataIntegrityViolationException mismatch) {
            if (!questionEvidenceMismatch(mismatch)) throw mismatch;
            var reason = stored.values().stream().anyMatch(row -> !row.valid())
                    ? RevisionIntegrityException.Reason.INVALID_STORED_REVISION
                    : RevisionIntegrityException.Reason.IDENTITY_CONFLICT;
            throw new RevisionIntegrityException(reason);
        }
    }

    private static boolean questionEvidenceMismatch(DataIntegrityViolationException failure) {
        if (failure.getCause() instanceof SQLException sqlFailure) {
            for (var cause : sqlFailure) {
                if (cause instanceof SQLException sql && sql.getErrorCode() == 1452
                        && sql.getMessage() != null && sql.getMessage().contains("fk_revision_item_scenario_question")) return true;
            }
        }
        return false;
    }

    private static byte[] optionEvidence(List<QuestionRevision.Option> options) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var evidence = digest.digest();
            var hexIds = HexFormat.of().withUpperCase();
            for (var option : options) {
                var id = hexIds.formatHex(bytes(option.id()));
                var text = id + ":" + option.authoredPosition() + ":" + option.sourceKey();
                var optionHash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
                digest.update(evidence);
                evidence = digest.digest(optionHash);
            }
            return evidence;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Scenario option evidence is unavailable", impossible);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<QuizRevision> findById(UUID ownerId, UUID revisionId) {
        return QuizRevisionRepository.super.findById(ownerId, revisionId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<QuizRevision> findByIds(UUID ownerId, Collection<UUID> revisionIds) {
        return read(ownerId, revisionIds, false);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<AuthorLayout> findAuthorLayout(UUID quizId, UUID ownerId, UUID revisionId) {
        try {
            var parameters = Map.of("quiz", bytes(quizId), "owner", bytes(ownerId), "revision", bytes(revisionId));
            var roots = jdbc.query("""
                    SELECT schema_version, section_count, case_count FROM quiz_revisions
                    WHERE id=:revision AND quiz_id=:quiz AND owner_id=:owner
                    """, parameters, (row, index) -> new AuthorRoot(row.getInt("schema_version"),
                    row.getInt("section_count"), row.getInt("case_count")));
            if (roots.isEmpty()) return Optional.empty();
            var root = roots.get(0);
            if (root.version() < 1 || root.version() > 3)
                throw new RevisionIntegrityException(RevisionIntegrityException.Reason.UNSUPPORTED_VERSION);
            Map<UUID, AuthorQuestion> questions = new LinkedHashMap<>();
            jdbc.query("""
                    SELECT i.id, i.question_revision_id,
                           CASE
                             WHEN q.difficulty_scale_version IS NULL AND q.difficulty_grade IS NULL
                               THEN CASE q.difficulty WHEN 'EASY' THEN -2 WHEN 'MEDIUM' THEN -3 WHEN 'HARD' THEN -4 END
                             WHEN CAST(q.difficulty_scale_version AS BINARY) = CAST('difficulty-scale/v1' AS BINARY)
                               THEN q.difficulty_grade
                           END AS grade
                    FROM quiz_revision_items i JOIN question_revisions q ON q.id=i.question_revision_id
                    WHERE i.quiz_revision_id=:revision ORDER BY i.authored_position
                    """, parameters, row -> {
                try {
                    // A negative grade denotes a legacy projection; a positive grade was recorded with the v1 scale.
                    int grade = row.getInt("grade");
                    var level = new DifficultyLevel(DifficultyLevel.V1, Math.abs(grade));
                    questions.put(uuid(row, "id"), new AuthorQuestion(uuid(row, "question_revision_id"),
                            level.legacyProjection(), grade > 0 ? level : null));
                } catch (IllegalArgumentException invalid) {
                    throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
                }
            });
            var sectionRows = root.version() == 1 ? List.<RevisionSection>of()
                    : sections.read(Map.of(revisionId, root.sections()), false).get(revisionId);
            var blocks = root.version() == 3 ? cases.read(Map.of(revisionId, root.cases()), false).get(revisionId)
                    : List.<RevisionCaseBlock>of();
            var itemIds = List.copyOf(questions.keySet());
            validateAuthorLayout(itemIds, sectionRows, blocks);
            var bindings = blocks.stream().map(block -> new CaseContent.Binding(block.id(), block.stimulusRevisionId()))
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return Optional.of(new AuthorLayout(root.version(), RevisionStructure.from(revisionId, itemIds, sectionRows, blocks),
                    Map.copyOf(questions), bindings));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private static void validateAuthorLayout(List<UUID> itemIds, List<RevisionSection> sections,
                                             List<RevisionCaseBlock> blocks) {
        if (sections.isEmpty()) return;
        requireStored(sections.stream().flatMap(section -> section.itemIds().stream()).toList().equals(itemIds));
        var sectionOrder = new HashMap<UUID, Integer>();
        var membership = new HashMap<UUID, UUID>();
        sections.forEach(section -> {
            sectionOrder.put(section.id(), section.authoredPosition());
            section.itemIds().forEach(item -> membership.put(item, section.id()));
        });
        var claimed = new HashSet<UUID>();
        int previousSection = -1;
        int previousCase = -1;
        for (var block : blocks) {
            Integer position = sectionOrder.get(block.sectionId());
            requireStored(position != null && (position > previousSection
                    || (position == previousSection && block.authoredPosition() > previousCase)));
            requireStored(block.itemIds().stream().allMatch(item -> block.sectionId().equals(membership.get(item))
                    && claimed.add(item)));
            previousSection = position;
            previousCase = block.authoredPosition();
        }
    }

    private static void requireStored(boolean valid) {
        if (!valid) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
    }

    private record AuthorRoot(int version, int sections, int cases) { }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<QuizRevision> findByIdForShare(UUID ownerId, UUID revisionId) {
        try {
            return read(ownerId, List.of(revisionId), true).stream().findFirst();
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private List<QuizRevision> read(UUID ownerId, Collection<UUID> revisionIds, boolean current) {
        Objects.requireNonNull(ownerId, "ownerId must not be null");
        Objects.requireNonNull(revisionIds, "revisionIds must not be null");
        List<UUID> ids = revisionIds.stream().map(Objects::requireNonNull).distinct().toList();
        Map<UUID, QuizRevision> result = new HashMap<>();
        String lock = current ? " FOR SHARE" : "";
        try {
            for (int start = 0; start < ids.size(); start += SQL_BATCH) {
                List<UUID> part = ids.subList(start, Math.min(start + SQL_BATCH, ids.size()));
                Map<String, Object> parameters = Map.of("owner", bytes(ownerId), "ids", binaryIds(part));
                List<Root> roots = jdbc.query("""
                        SELECT * FROM quiz_revisions WHERE owner_id = :owner AND id IN (:ids)
                        """ + lock, parameters, (rs, row) -> new Root(uuid(rs, "id"), uuid(rs, "quiz_id"),
                        uuid(rs, "owner_id"), rs.getInt("schema_version"), rs.getString("title"), rs.getString("description"),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getInt("schema_version") == 2 || rs.getInt("schema_version") == 3 ? rs.getInt("section_count") : 0,
                        rs.getInt("schema_version") == 3 ? rs.getInt("case_count") : 0));
                if (roots.isEmpty()) continue;
                Map<String, Object> scoped = Map.of("ids", binaryIds(roots.stream().map(Root::id).toList()));
                List<ItemRow> items = jdbc.query("""
                        SELECT i.id AS item_id, i.quiz_revision_id, i.authored_position AS item_position, q.*
                        FROM quiz_revision_items i JOIN question_revisions q ON q.id = i.question_revision_id
                        WHERE i.quiz_revision_id IN (:ids) ORDER BY i.quiz_revision_id, i.authored_position
                        """ + lock, scoped, (rs, row) -> new ItemRow(uuid(rs, "quiz_revision_id"), uuid(rs, "item_id"),
                        rs.getInt("item_position"), question(rs)));
                // A locking outer SELECT does not make a nested subquery a current read.
                // Both membership and option rows must see the same newly published revision.
                Map<UUID, List<QuestionRevision.Option>> options = readOptions("""
                        EXISTS (SELECT 1 FROM quiz_revision_items i
                                WHERE i.question_revision_id = o.question_revision_id AND i.quiz_revision_id IN (:ids)
                        """ + lock + ")", scoped, current);
                Map<UUID, List<QuizRevision.Item>> byRoot = new HashMap<>();
                items.forEach(item -> byRoot.computeIfAbsent(item.rootId(), ignored -> new ArrayList<>())
                        .add(new QuizRevision.Item(item.id(), item.position(),
                                withOptions(item.question(), options.getOrDefault(item.question().id(), List.of())))));
                Map<UUID, Integer> structured = new LinkedHashMap<>();
                roots.stream().filter(root -> root.schemaVersion() == 2 || root.schemaVersion() == 3)
                        .forEach(root -> structured.put(root.id(), root.sectionCount()));
                var layouts = sections.read(structured, current);
                Map<UUID, Integer> cased = new LinkedHashMap<>();
                roots.stream().filter(root -> root.schemaVersion() == 3).forEach(root -> cased.put(root.id(), root.caseCount()));
                var blocks = cases.read(cased, current);
                var graphs = scenarioGraphs.read(roots.stream().filter(root -> root.schemaVersion() == QuizRevision.SCENARIO_FORMAT)
                        .map(Root::id).toList(), id -> byRoot.getOrDefault(id, List.of()).size(), current);
                roots.forEach(root -> {
                    var storedCases = blocks.getOrDefault(root.id(), List.of());
                    var revision = new QuizRevision(root.id(), root.quizId(), root.ownerId(),
                        root.schemaVersion(), root.title(), root.description(), root.createdAt(), byRoot.getOrDefault(root.id(), List.of()),
                        layouts.getOrDefault(root.id(), List.of()), storedCases, graphs.get(root.id()));
                    if (!revision.caseBlocks().equals(storedCases))
                        throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
                    result.put(root.id(), revision);
                });
            }
        } catch (DataAccessException failure) {
            // Sanitize before any public read exits through the repository transaction interceptor.
            throw SafeDataAccess.sanitize(failure);
        } catch (IllegalArgumentException exception) {
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        }
        return ids.stream().filter(result::containsKey).map(result::get).toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, LearningPublicationItems.Item> firstOccurrences(UUID learner, LearningSession.Source source, List<UUID> ids) {
        // Position is unique within a revision. Return one occurrence for each scheduled question.
        return learningItems(learner, source, ids, """
                i.authored_position IN (
                    SELECT MIN(authored_position) FROM quiz_revision_items
                    WHERE quiz_revision_id=:revision AND question_revision_id IN (:ids)
                    GROUP BY question_revision_id)
                """, row -> row.binding().questionRevisionId());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, LearningPublicationItems.Item> savedOccurrences(UUID learner, LearningSession.Source source, List<UUID> ids) {
        return learningItems(learner, source, ids, "i.id IN (:ids)", BoundItem::id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<LearningPublicationItems.Reference, LearningPublicationItems.Item> occurrences(
            UUID learner, List<LearningPublicationItems.Reference> references, boolean first) {
        var result = new HashMap<LearningPublicationItems.Reference, LearningPublicationItems.Item>();
        String key = first ? "i.question_revision_id" : "i.id";
        String occurrence = first ? """
                AND i.authored_position=(SELECT MIN(x.authored_position) FROM quiz_revision_items x
                    WHERE x.quiz_revision_id=i.quiz_revision_id AND x.question_revision_id=i.question_revision_id)
                """ : "";
        try {
            for (int start = 0; start < references.size(); start += SQL_BATCH) {
                var part = references.subList(start, Math.min(start + SQL_BATCH, references.size()));
                var keys = part.stream().map(ref ->
                        new Object[]{bytes(ref.publication().quizRevisionId()), bytes(ref.id())}).toList();
                record Selected(LearningPublicationItems.Reference reference, BoundItem item) { }
                var selected = jdbc.query("""
                        SELECT r.quiz_id,r.id revision_id,r.schema_version,i.id source_id,i.question_revision_id,
                               b.response_contract_id,b.response_contract_version,b.scoring_contract_id,b.scoring_contract_version,b.binding_hash
                        FROM quiz_revision_items i JOIN quiz_revisions r ON r.id=i.quiz_revision_id
                        JOIN question_revision_contract_bindings b ON b.question_revision_id=i.question_revision_id
                        WHERE r.owner_id=:owner AND (i.quiz_revision_id,%s) IN (:keys)
                        """.formatted(key) + occurrence, Map.of("owner", bytes(learner), "keys", keys), (row, index) -> {
                    var source = new LearningSession.Source(1, uuid(row, "quiz_id"), uuid(row, "revision_id"), row.getInt("schema_version"));
                    var item = new BoundItem(uuid(row, "source_id"), verifiedBinding(row));
                    var reference = new LearningPublicationItems.Reference(source, first ? item.binding().questionRevisionId() : item.id());
                    return new Selected(reference, item);
                });
                var questions = readQuestions(selected.stream().map(row -> row.item().binding().questionRevisionId()).distinct().toList());
                for (var row : selected) {
                    var item = row.item();
                    result.put(row.reference(), new LearningPublicationItems.Item(
                            item.id(), questions.get(item.binding().questionRevisionId()), item.binding()));
                }
            }
            return result;
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        } catch (ContractResolutionException | IllegalArgumentException failure) {
            throw new LearningFormException(LearningFormException.Reason.CORRUPT);
        }
    }

    private Map<UUID, LearningPublicationItems.Item> learningItems(UUID learner, LearningSession.Source source, List<UUID> ids,
            String membershipPredicate, Function<BoundItem, UUID> key) {
        var result = new HashMap<UUID, LearningPublicationItems.Item>();
        try {
            for (int start = 0; start < ids.size(); start += SQL_BATCH) {
                var part = ids.subList(start, Math.min(start + SQL_BATCH, ids.size()));
                var params = Map.of("ids", binaryIds(part), "revision", bytes(source.quizRevisionId()),
                        "quiz", bytes(source.quizId()), "owner", bytes(learner), "version", source.revisionSchemaVersion());
                var selected = jdbc.query("""
                        SELECT i.id AS source_id, i.question_revision_id, b.response_contract_id,b.response_contract_version,
                               b.scoring_contract_id,b.scoring_contract_version,b.binding_hash
                        FROM quiz_revision_items i JOIN quiz_revisions r ON r.id=i.quiz_revision_id
                        JOIN question_revision_contract_bindings b ON b.question_revision_id=i.question_revision_id
                        WHERE r.id=:revision AND r.quiz_id=:quiz AND r.owner_id=:owner AND r.schema_version=:version
                        """ + " AND " + membershipPredicate, params, (rs, n) -> {
                    var binding = new QuestionContractBinding(
                        uuid(rs,"question_revision_id"), new ContractVersion(rs.getString("response_contract_id"),
                        rs.getInt("response_contract_version")), new ContractVersion(rs.getString("scoring_contract_id"),
                        rs.getInt("scoring_contract_version")));
                    if (!binding.fingerprint().equals(rs.getString("binding_hash"))) {
                        throw new LearningFormException(LearningFormException.Reason.CORRUPT);
                    }
                    return new BoundItem(uuid(rs, "source_id"), binding);
                });
                var questions = readQuestions(selected.stream().map(row -> row.binding().questionRevisionId()).distinct().toList());
                for (var row : selected) {
                    var question = questions.get(row.binding().questionRevisionId());
                    result.put(key.apply(row), new LearningPublicationItems.Item(row.id(), question, row.binding()));
                }
            }
            return result;
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        } catch (ContractResolutionException | IllegalArgumentException failure) {
            // Invalid stored identifiers, enum values or revision material are not caller-supplied input.
            throw new LearningFormException(LearningFormException.Reason.CORRUPT);
        }
    }

    private record BoundItem(UUID id, QuestionContractBinding binding) { }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<BoundQuestion> findLiveResponseQuestion(UUID revisionId, UUID itemId) {
        try {
            var bindings = jdbc.query("""
                    SELECT b.question_revision_id, b.response_contract_id, b.response_contract_version,
                           b.scoring_contract_id, b.scoring_contract_version, b.binding_hash
                    FROM quiz_publications p JOIN quiz_revisions r ON r.id=p.revision_id AND r.quiz_id=p.quiz_id
                    JOIN quiz_revision_items i ON i.quiz_revision_id=r.id
                    JOIN question_revision_contract_bindings b ON b.question_revision_id=i.question_revision_id
                    WHERE p.revision_id=:revision AND r.schema_version=1 AND i.id=:item
                    """, Map.of("revision", bytes(revisionId), "item", bytes(itemId)), (row, index) -> verifiedBinding(row));
            return bindings.stream().findFirst().map(binding -> {
                UUID questionId = binding.questionRevisionId();
                var question = readQuestions(List.of(questionId)).get(questionId);
                if (question == null) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
                return new BoundQuestion(question, binding);
            });
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        } catch (ContractResolutionException failure) {
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        }
    }

    private static QuestionContractBinding verifiedBinding(ResultSet row) throws SQLException {
        var binding = new QuestionContractBinding(uuid(row, "question_revision_id"),
                new ContractVersion(row.getString("response_contract_id"), row.getInt("response_contract_version")),
                new ContractVersion(row.getString("scoring_contract_id"), row.getInt("scoring_contract_version")));
        if (!binding.fingerprint().equals(row.getString("binding_hash"))) {
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        }
        return binding;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, SectionQuestion> findSectionQuestions(UUID ownerId, UUID revisionId, Set<UUID> sourceItemIds) {
        var requested = sourceItemIds.stream().sorted().toList();
        var result = new HashMap<UUID, SectionQuestion>();
        try {
            for (int start = 0; start < requested.size(); start += SQL_BATCH) {
                var batch = requested.subList(start, Math.min(requested.size(), start + SQL_BATCH));
                var selected = jdbc.query("""
                        SELECT i.id AS source_id, i.question_revision_id, b.response_contract_id,b.response_contract_version,
                               b.scoring_contract_id,b.scoring_contract_version,b.binding_hash
                        FROM quiz_revision_items i JOIN quiz_revisions r ON r.id=i.quiz_revision_id
                        JOIN question_revision_contract_bindings b ON b.question_revision_id=i.question_revision_id
                        WHERE r.id=:revision AND r.owner_id=:owner AND r.schema_version IN (2,3) AND i.id IN (:items)
                        """, Map.of("revision", bytes(revisionId), "owner", bytes(ownerId), "items", binaryIds(batch)), (row, index) -> {
                    return new BoundItem(uuid(row, "source_id"), verifiedBinding(row));
                });
                var questions = readQuestions(selected.stream().map(row -> row.binding().questionRevisionId()).distinct().toList());
                for (var row : selected) {
                    var question = questions.get(row.binding().questionRevisionId());
                    if (question == null) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
                    result.put(row.id(), new SectionQuestion(question, row.binding()));
                }
            }
            return Map.copyOf(result);
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        } catch (ContractResolutionException failure) {
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public ScenarioExecutionSource.Source readGraph(UUID owner, UUID quiz, UUID revision) {
        try {
            var p = Map.of("owner", bytes(owner), "quiz", bytes(quiz), "revision", bytes(revision));
            var counts = jdbc.query("""
                    SELECT g.item_count FROM quiz_revisions r JOIN quiz_scenario_graphs g ON g.quiz_revision_id=r.id
                    JOIN quiz_scenario_publication_keys k ON k.quiz_revision_id=r.id AND k.published_revision_id=r.id
                    WHERE r.id=:revision AND r.owner_id=:owner AND r.quiz_id=:quiz
                      AND r.schema_version=4 AND g.entry_node_id IS NOT NULL
                    """, p, (row, index) -> row.getInt(1));
            if (counts.size() != 1) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
            Map<UUID, UUID> members = new HashMap<>();
            Map<UUID, Integer> optionCounts = new HashMap<>();
            jdbc.query("""
                    SELECT i.id,i.question_revision_id,k.stored_option_count FROM quiz_revision_items i
                    JOIN quiz_scenario_question_keys k ON k.question_revision_id=i.question_revision_id
                    WHERE i.quiz_revision_id=:revision AND (i.scenario_content_evidence=k.content_evidence
                       OR (i.scenario_content_evidence IS NULL AND k.option_count=k.stored_option_count))
                    """, p,
                    (org.springframework.jdbc.core.RowCallbackHandler) row -> {
                        var id = uuid(row, "id");
                        members.put(id, uuid(row, "question_revision_id"));
                        optionCounts.put(id, row.getInt("stored_option_count"));
                    });
            if (counts.get(0) != members.size()) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
            var graph = scenarioGraphs.read(List.of(revision), id -> members.size(), false).get(revision);
            return new ScenarioExecutionSource.Source(graph, members, optionCounts);
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> sourceQuestionIds(UUID quiz, UUID revision) {
        try {
            return jdbc.query("""
                    SELECT DISTINCT q.question_id FROM quiz_revisions r
                    JOIN quiz_revision_items i ON i.quiz_revision_id=r.id
                    JOIN question_revisions q ON q.id=i.question_revision_id
                    WHERE r.id=:revision AND r.quiz_id=:quiz AND r.schema_version=4 AND q.schema_version=1
                    """, Map.of("revision", bytes(revision), "quiz", bytes(quiz)),
                    (row, index) -> uuid(row, "question_id"));
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public QuestionRevision readQuestion(UUID owner, UUID revision, UUID sourceItem) {
        try {
            var ids = jdbc.query("""
                    SELECT i.question_revision_id FROM quiz_revision_items i JOIN quiz_revisions r ON r.id=i.quiz_revision_id
                    WHERE r.id=:revision AND r.owner_id=:owner AND r.schema_version=4 AND i.id=:item
                    """, Map.of("revision", bytes(revision), "owner", bytes(owner), "item", bytes(sourceItem)),
                    (row, index) -> uuid(row, "question_revision_id"));
            if (ids.size() != 1) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
            var value = readQuestions(ids).get(ids.get(0));
            if (value == null) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
            return value;
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<UUID, QuestionRevision> readQuestions(UUID owner, UUID revision, Set<UUID> sourceItems) {
        if (sourceItems.isEmpty()) return Map.of();
        try {
            var ids = new HashMap<UUID, UUID>();
            jdbc.query("""
                    SELECT i.id,i.question_revision_id FROM quiz_revision_items i JOIN quiz_revisions r ON r.id=i.quiz_revision_id
                    WHERE r.id=:revision AND r.owner_id=:owner AND r.schema_version=4 AND i.id IN (:items)
                    """, Map.of("revision", bytes(revision), "owner", bytes(owner), "items", sourceItems.stream()
                    .map(JdbcQuizRevisionRepository::bytes).toList()), (org.springframework.jdbc.core.RowCallbackHandler) row ->
                    ids.put(uuid(row, "id"), uuid(row, "question_revision_id")));
            var questions = readQuestions(ids.values().stream().distinct().toList());
            if (ids.size() != sourceItems.size() || !questions.keySet().containsAll(ids.values()))
                throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
            return ids.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                    Map.Entry::getKey, entry -> questions.get(entry.getValue())));
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean containsPublishedQuestion(UUID questionId, UUID questionRevisionId) {
        try {
            return !jdbc.query("""
                    SELECT 1 FROM question_revisions q
                    WHERE q.id=:revision AND q.question_id=:question
                      AND EXISTS (SELECT 1 FROM quiz_revision_items i
                                  JOIN quiz_publications p ON p.revision_id=i.quiz_revision_id
                                  WHERE i.question_revision_id=q.id)
                    """, Map.of("question", bytes(questionId), "revision", bytes(questionRevisionId)),
                    (row, index) -> true).isEmpty();
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<QuestionRevision> findPublishedQuestion(UUID questionId, UUID questionRevisionId) {
        try {
            if (!containsPublishedQuestion(questionId, questionRevisionId)) return Optional.empty();
            return Optional.ofNullable(readQuestions(List.of(questionRevisionId)).get(questionRevisionId));
        } catch (DataAccessException failure) { throw SafeDataAccess.sanitize(failure); }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insertRubricQuestion(QuestionRevision revision) {
        try {
            jdbc.update(questionInsert(List.of(revision)), questionParameters(revision));
            insertOptions(List.of(revision));
        } catch (DataAccessException failure) {
            throw SafeDataAccess.sanitize(failure);
        }
    }

    private Map<UUID, QuestionRevision> readQuestions(List<UUID> ids) {
        return readQuestions(ids, false);
    }

    private Map<UUID, QuestionRevision> readQuestions(List<UUID> ids, boolean current) {
        Map<UUID, QuestionRevision> result = new HashMap<>();
        for (int start = 0; start < ids.size(); start += SQL_BATCH) {
            Map<String, Object> parameters = Map.of("ids", binaryIds(ids.subList(start, Math.min(start + SQL_BATCH, ids.size()))));
            List<QuestionRevision> questions = jdbc.query("SELECT * FROM question_revisions WHERE id IN (:ids)"
                            + (current ? " FOR SHARE" : ""), parameters, (rs, row) -> question(rs));
            Map<UUID, List<QuestionRevision.Option>> options = readOptions("o.question_revision_id IN (:ids)", parameters, current);
            questions.forEach(question -> result.put(question.id(),
                    withOptions(question, options.getOrDefault(question.id(), List.of()))));
        }
        return result;
    }

    private Map<UUID, List<QuestionRevision.Option>> readOptions(String predicate, Map<String, ?> parameters, boolean current) {
        Map<UUID, List<QuestionRevision.Option>> result = new HashMap<>();
        jdbc.query("SELECT o.* FROM question_option_revisions o WHERE " + predicate + " ORDER BY o.authored_position"
                        + (current ? " FOR SHARE" : ""),
                parameters, (rs, row) -> {
                    result.computeIfAbsent(uuid(rs, "question_revision_id"), ignored -> new ArrayList<>())
                            .add(option(rs));
                    return row;
                });
        return result;
    }

    private static QuestionRevision.Option option(ResultSet row) throws SQLException {
        return new QuestionRevision.Option(uuid(row, "id"), row.getString("source_key"), row.getInt("authored_position"));
    }

    private QuestionRevision question(ResultSet rs) throws SQLException {
        try {
            var difficulty = Difficulty.valueOf(rs.getString("difficulty"));
            return new QuestionRevision(uuid(rs, "id"), uuid(rs, "question_id"), rs.getInt("schema_version"),
                    QuestionType.valueOf(rs.getString("question_type")), difficulty,
                    rs.getString("question_text"), rs.getString("content"), rs.getString("hint"), rs.getString("explanation"),
                    rs.getString("attachment_url"), uuid(rs, "attachment_asset_id"), rs.getTimestamp("created_at").toInstant(), List.of(),
                    JdbcDifficultyLevel.read(rs, difficulty), JdbcTopicIds.read(rs));
        } catch (IllegalArgumentException exception) {
            throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        }
    }

    private static QuestionRevision withOptions(QuestionRevision question, List<QuestionRevision.Option> options) {
        return new QuestionRevision(question.id(), question.questionId(), question.schemaVersion(), question.type(),
                question.difficulty(), question.questionText(), question.content(), question.hint(), question.explanation(),
                question.attachmentUrl(), question.attachmentAssetId(), question.createdAt(), options, question.difficultyLevel(), question.topicIds());
    }

    private MapSqlParameterSource questionParameters(QuestionRevision question) {
        return new MapSqlParameterSource().addValue("id", bytes(question.id()))
                .addValue("questionId", bytes(question.questionId())).addValue("version", question.schemaVersion())
                .addValue("type", question.type().name()).addValue("difficulty", question.difficulty().name())
                .addValue("difficultyScale", question.difficultyLevel() == null ? null : question.difficultyLevel().scaleVersion())
                .addValue("difficultyGrade", question.difficultyLevel() == null ? null : question.difficultyLevel().grade())
                .addValue("topics", PrivateSqlText.of(JdbcTopicIds.encode(question.topicIds())))
                .addValue("text", PrivateSqlText.of(question.questionText()))
                .addValue("content", PrivateSqlText.of(question.content()))
                .addValue("hint", PrivateSqlText.of(question.hint()))
                .addValue("explanation", PrivateSqlText.of(question.explanation()))
                .addValue("url", PrivateSqlText.of(question.attachmentUrl())).addValue("assetId", bytes(question.attachmentAssetId()))
                .addValue("created", Timestamp.from(question.createdAt()));
    }

    private void batch(String sql, List<MapSqlParameterSource> rows) {
        batch(jdbc, sql, rows);
    }

    static void batch(NamedParameterJdbcTemplate jdbc, String sql, List<MapSqlParameterSource> rows) {
        for (int start = 0; start < rows.size(); start += SQL_BATCH) {
            jdbc.batchUpdate(sql, rows.subList(start, Math.min(start + SQL_BATCH, rows.size()))
                    .toArray(MapSqlParameterSource[]::new));
        }
    }

    static List<byte[]> binaryIds(List<UUID> ids) {
        return ids.stream().map(JdbcQuizRevisionRepository::bytes).toList();
    }

    static byte[] bytes(UUID id) {
        return id == null ? null : ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    static UUID uuid(ResultSet rs, String column) throws SQLException {
        byte[] value = rs.getBytes(column);
        if (value == null) return null;
        if (value.length != 16) throw new RevisionIntegrityException(RevisionIntegrityException.Reason.INVALID_STORED_REVISION);
        ByteBuffer buffer = ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private record ItemRow(UUID rootId, UUID id, int position, QuestionRevision question) { }
    private record ScenarioQuestionKey(UUID id, Integer sealedCount, int storedCount) { }
    private record StoredScenarioQuestion(QuestionRevision question, byte[] evidence, boolean valid) { }
    private record ScenarioQuestionWrites(Set<UUID> inserted, Set<UUID> pendingEvidence) { }
    private record Root(UUID id, UUID quizId, UUID ownerId, int schemaVersion, String title, String description,
                        java.time.Instant createdAt, int sectionCount, int caseCount) { }
}
