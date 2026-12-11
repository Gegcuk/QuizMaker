package uk.gegc.quizmaker.features.quiz.infra.mapping;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.category.domain.model.Category;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.quiz.api.dto.CreateQuizRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizDto;
import uk.gegc.quizmaker.features.quiz.api.dto.UpdateQuizRequest;
import uk.gegc.quizmaker.features.quiz.domain.model.Quiz;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.Visibility;
import uk.gegc.quizmaker.features.tag.domain.model.Tag;
import uk.gegc.quizmaker.features.user.domain.model.User;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for QuizMapper, specifically testing question count handling
 */
@DisplayName("QuizMapper Tests")
class QuizMapperTest {

    @Test
    void privateMarkerIsExplicitForOwnerAndAbsentFromOtherPayloads() throws Exception {
        Quiz quiz = createQuiz();
        var json = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        QuizMapper mapper = new QuizMapper();
        assertThat(json.valueToTree(mapper.toDto(quiz, 1)).has("isNew")).isFalse();
        assertThat(json.valueToTree(mapper.toDto(quiz, 1, true)).path("isNew").asBoolean()).isTrue();
        assertThat(json.valueToTree(mapper.toDto(quiz, 1, false)).path("isNew").asBoolean()).isFalse();
    }

    @Test
    void learningShuffleDefaultsOffAndPatchDistinguishesOmissionFromFalse() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var createType = uk.gegc.quizmaker.features.quiz.api.dto.CreateQuizRequest.class;
        var updateType = uk.gegc.quizmaker.features.quiz.api.dto.UpdateQuizRequest.class;
        var old = mapper.toEntity(json.readValue("{}", createType), creator, category, Set.of());
        assertThat(mapper.toDto(old, 0).shuffleLearningQuestions()).isFalse();
        var enabled = mapper.toEntity(json.readValue("{\"shuffleLearningQuestions\":true}", createType), creator, category, Set.of());
        mapper.updateEntity(enabled, json.readValue("{\"title\":\"Renamed quiz\"}", updateType), null, null);
        assertThat(mapper.toDto(enabled, 0).shuffleLearningQuestions()).isTrue();
        mapper.updateEntity(enabled, json.readValue("{\"shuffleLearningQuestions\":false}", updateType), null, null);
        assertThat(mapper.toDto(enabled, 0).shuffleLearningQuestions()).isFalse();
    }

    private QuizMapper mapper;
    private User creator;
    private Category category;

    @BeforeEach
    void setUp() {
        mapper = new QuizMapper();
        
        creator = new User();
        creator.setId(UUID.randomUUID());
        creator.setUsername("testuser");
        
        category = new Category();
        category.setId(UUID.randomUUID());
        category.setName("Test Category");
    }

    @Test
    void toEntity_mapsAuthoringFieldsAndUsesDraftStatus() {
        Tag safety = new Tag(UUID.randomUUID(), "Safety", null);
        var request = new CreateQuizRequest("Workshop induction", "Workshop safety rules", Visibility.PUBLIC,
                Difficulty.HARD, true, true, 20, 15, category.getId(), List.of(safety.getId()));

        Quiz quiz = mapper.toEntity(request, creator, category, Set.of(safety));

        assertThat(quiz.getCreator()).isSameAs(creator);
        assertThat(quiz.getCategory()).isSameAs(category);
        assertThat(quiz.getTitle()).isEqualTo(request.title());
        assertThat(quiz.getDescription()).isEqualTo(request.description());
        assertThat(quiz.getVisibility()).isEqualTo(Visibility.PUBLIC);
        assertThat(quiz.getDifficulty()).isEqualTo(Difficulty.HARD);
        assertThat(quiz.getStatus()).isEqualTo(QuizStatus.DRAFT);
        assertThat(quiz.getEstimatedTime()).isEqualTo(20);
        assertThat(quiz.getIsRepetitionEnabled()).isTrue();
        assertThat(quiz.getIsTimerEnabled()).isTrue();
        assertThat(quiz.getTimerDuration()).isEqualTo(15);
        assertThat(quiz.getTags()).containsExactly(safety);
    }

    @Test
    void updateEntity_changesSuppliedValuesAndKeepsOmittedFields() {
        Quiz quiz = createQuiz();
        Tag safety = new Tag(UUID.randomUUID(), "Safety", null);
        quiz.setTags(Set.of(safety));
        quiz.setDescription("Workshop safety rules");
        quiz.setStatus(QuizStatus.PUBLISHED);
        quiz.setIsTimerEnabled(true);
        quiz.setTimerDuration(15);
        var request = new UpdateQuizRequest("Workshop induction", null, null, null, null, false,
                null, null, null, null);

        mapper.updateEntity(quiz, request, null, null);

        assertThat(quiz.getTitle()).isEqualTo("Workshop induction");
        assertThat(quiz.getIsTimerEnabled()).isFalse();
        assertThat(quiz.getTimerDuration()).isEqualTo(15);
        assertThat(quiz.getDescription()).isEqualTo("Workshop safety rules");
        assertThat(quiz.getVisibility()).isEqualTo(Visibility.PRIVATE);
        assertThat(quiz.getStatus()).isEqualTo(QuizStatus.PUBLISHED);
        assertThat(quiz.getCategory()).isSameAs(category);
        assertThat(quiz.getTags()).containsExactly(safety);
    }

    @Test
    void updateEntity_replacesCategoryAndTagsWithResolvedAssociations() {
        Quiz quiz = createQuiz();
        quiz.setTags(Set.of(new Tag(UUID.randomUUID(), "Safety", null)));
        var workshopCategory = new Category();
        workshopCategory.setId(UUID.randomUUID());
        workshopCategory.setName("Workshop training");
        Tag induction = new Tag(UUID.randomUUID(), "Induction", null);
        Tag workshop = new Tag(UUID.randomUUID(), "Workshop", null);
        var request = new UpdateQuizRequest(null, null, null, null, null, null, null, null,
                workshopCategory.getId(), List.of(induction.getId(), workshop.getId()));

        mapper.updateEntity(quiz, request, workshopCategory, Set.of(induction, workshop));

        assertThat(quiz.getCategory()).isSameAs(workshopCategory);
        assertThat(quiz.getTags()).containsExactlyInAnyOrder(induction, workshop);
    }

    @Test
    @DisplayName("toDto(quiz, questionCount) includes provided question count")
    void toDto_withQuestionCount_includesCount() {
        // Given
        Quiz quiz = createQuiz();
        int questionCount = 42;
        
        // When
        QuizDto result = mapper.toDto(quiz, questionCount);
        
        // Then
        assertThat(result).isNotNull();
        assertThat(result.questionCount()).isEqualTo(42);
        assertThat(result.id()).isEqualTo(quiz.getId());
        assertThat(result.title()).isEqualTo(quiz.getTitle());
    }

    @Test
    @DisplayName("toDto(quiz) with loaded questions returns correct count")
    void toDto_withLoadedQuestions_countsFromCollection() {
        // Given
        Quiz quiz = createQuiz();
        
        // Add 5 questions to the quiz
        Set<Question> questions = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            Question q = new Question();
            q.setId(UUID.randomUUID());
            questions.add(q);
        }
        quiz.setQuestions(questions);
        
        // When
        QuizDto result = mapper.toDto(quiz);
        
        // Then
        assertThat(result).isNotNull();
        assertThat(result.questionCount()).isEqualTo(5);
    }

    @Test
    @DisplayName("toDto(quiz) without loaded questions returns 0")
    void toDto_withoutLoadedQuestions_returnsZero() {
        // Given
        Quiz quiz = createQuiz();
        quiz.setQuestions(null); // Questions not loaded
        
        // When
        QuizDto result = mapper.toDto(quiz);
        
        // Then
        assertThat(result).isNotNull();
        assertThat(result.questionCount()).isEqualTo(0);
    }

    @Test
    @DisplayName("toDto(quiz) with empty questions collection returns 0")
    void toDto_withEmptyQuestions_returnsZero() {
        // Given
        Quiz quiz = createQuiz();
        quiz.setQuestions(new HashSet<>()); // Empty collection
        
        // When
        QuizDto result = mapper.toDto(quiz);
        
        // Then
        assertThat(result).isNotNull();
        assertThat(result.questionCount()).isEqualTo(0);
    }

    @Test
    @DisplayName("toDto maps all quiz fields correctly including questionCount")
    void toDto_mapsAllFieldsCorrectly() {
        // Given
        Quiz quiz = createQuiz();
        quiz.setTitle("Test Quiz Title");
        quiz.setDescription("Test Description");
        quiz.setVisibility(Visibility.PUBLIC);
        quiz.setDifficulty(Difficulty.HARD);
        quiz.setStatus(QuizStatus.PUBLISHED);
        quiz.setEstimatedTime(30);
        quiz.setIsRepetitionEnabled(true);
        quiz.setIsTimerEnabled(true);
        quiz.setTimerDuration(45);
        Instant createdAt = Instant.parse("2025-05-19T10:00:00Z");
        Instant updatedAt = Instant.parse("2025-05-19T11:30:00Z");
        quiz.setCreatedAt(createdAt);
        quiz.setUpdatedAt(updatedAt);
        
        Tag tag1 = new Tag();
        tag1.setId(UUID.randomUUID());
        Tag tag2 = new Tag();
        tag2.setId(UUID.randomUUID());
        quiz.setTags(Set.of(tag1, tag2));
        
        int questionCount = 15;
        
        // When
        QuizDto result = mapper.toDto(quiz, questionCount);
        
        // Then
        assertThat(result.id()).isEqualTo(quiz.getId());
        assertThat(result.creatorId()).isEqualTo(creator.getId());
        assertThat(result.categoryId()).isEqualTo(category.getId());
        assertThat(result.title()).isEqualTo("Test Quiz Title");
        assertThat(result.description()).isEqualTo("Test Description");
        assertThat(result.visibility()).isEqualTo(Visibility.PUBLIC);
        assertThat(result.difficulty()).isEqualTo(Difficulty.HARD);
        assertThat(result.status()).isEqualTo(QuizStatus.PUBLISHED);
        assertThat(result.estimatedTime()).isEqualTo(30);
        assertThat(result.isRepetitionEnabled()).isTrue();
        assertThat(result.timerEnabled()).isTrue();
        assertThat(result.timerDuration()).isEqualTo(45);
        assertThat(result.tagIds()).containsExactlyInAnyOrder(tag1.getId(), tag2.getId());
        assertThat(result.questionCount()).isEqualTo(15);
        assertThat(result.createdAt()).isEqualTo(createdAt);
        assertThat(result.updatedAt()).isEqualTo(updatedAt);
    }

    private Quiz createQuiz() {
        Quiz quiz = new Quiz();
        quiz.setId(UUID.randomUUID());
        quiz.setCreator(creator);
        quiz.setCategory(category);
        quiz.setTitle("Test Quiz");
        quiz.setDescription("Test Description");
        quiz.setVisibility(Visibility.PRIVATE);
        quiz.setDifficulty(Difficulty.MEDIUM);
        quiz.setStatus(QuizStatus.DRAFT);
        quiz.setTags(new HashSet<>());
        return quiz;
    }
}

