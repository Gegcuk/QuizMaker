package uk.gegc.quizmaker.features.ai.application.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gegc.quizmaker.features.ai.api.dto.StructuredQuestion;
import uk.gegc.quizmaker.features.ai.api.dto.StructuredQuestionRequest;
import uk.gegc.quizmaker.features.ai.api.dto.StructuredQuestionResponse;
import uk.gegc.quizmaker.features.ai.application.AiProviderTaskScheduler;
import uk.gegc.quizmaker.features.ai.application.ChunkGenerationBuffer;
import uk.gegc.quizmaker.features.ai.application.GenerationDeadlineExceededException;
import uk.gegc.quizmaker.features.ai.application.PromptTemplateService;
import uk.gegc.quizmaker.features.ai.application.ProviderDeadline;
import uk.gegc.quizmaker.features.ai.application.StructuredAiClient;
import uk.gegc.quizmaker.features.ai.infra.parser.QuestionResponseParser;
import uk.gegc.quizmaker.features.ai.infra.schema.QuestionSchemaRegistry;
import uk.gegc.quizmaker.features.billing.api.dto.ReleaseResultDto;
import uk.gegc.quizmaker.features.billing.api.dto.ReservationDto;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.billing.domain.model.ReservationState;
import uk.gegc.quizmaker.features.quiz.domain.model.BillingState;
import uk.gegc.quizmaker.features.document.domain.model.Document;
import uk.gegc.quizmaker.features.document.domain.model.DocumentChunk;
import uk.gegc.quizmaker.features.document.domain.repository.DocumentRepository;
import uk.gegc.quizmaker.features.question.application.QuestionContentShuffler;
import uk.gegc.quizmaker.features.question.application.QuestionContentValidationService;
import uk.gegc.quizmaker.features.question.application.impl.QuestionContentValidationServiceImpl;
import uk.gegc.quizmaker.features.question.infra.factory.QuestionHandlerFactory;
import uk.gegc.quizmaker.features.question.infra.handler.McqSingleHandler;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizScope;
import uk.gegc.quizmaker.features.quiz.application.generation.ProviderUsageService;
import uk.gegc.quizmaker.features.quiz.domain.events.QuizGenerationCompletedEvent;
import uk.gegc.quizmaker.features.quiz.domain.events.QuizGenerationCoverageReconciledEvent;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationCoverageOutcome;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationJob;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.config.AiRateLimitConfig;
import uk.gegc.quizmaker.shared.exception.AIResponseParseException;
import uk.gegc.quizmaker.shared.exception.AiServiceException;
import uk.gegc.quizmaker.shared.testing.DirectAiProviderTaskScheduler;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("AI Quiz Generation Failure Scenarios")
class AiQuizGenerationFailureScenariosTest {

    @Mock
    private ChatClient chatClient;
    @Mock
    private DocumentRepository documentRepository;
    @Mock
    private PromptTemplateService promptTemplateService;
    @Mock
    private QuestionResponseParser questionResponseParser;
    @Mock
    private QuizGenerationJobRepository jobRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    private final AiRateLimitConfig rateLimitConfig = new AiRateLimitConfig();
    @Mock
    private InternalBillingService internalBillingService;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private StructuredAiClient structuredAiClient;
    @Mock
    private QuestionContentValidationService questionContentValidationService;
    @Mock
    private ProviderUsageService providerUsageService;

    private AiQuizGenerationServiceImpl service;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = spy(new AiQuizGenerationServiceImpl(
                chatClient,
                documentRepository,
                promptTemplateService,
                questionResponseParser,
                jobRepository,
                userRepository,
                objectMapper,
                eventPublisher,
                rateLimitConfig,
                internalBillingService,
                transactionTemplate,
                structuredAiClient,
                new QuestionContentShuffler(objectMapper),
                questionContentValidationService,
                providerUsageService,
                DirectAiProviderTaskScheduler.INSTANCE
        ));
        lenient().when(transactionTemplate.execute(any()))
                .thenAnswer(invocation -> {
                    @SuppressWarnings("unchecked")
                    TransactionCallback<Object> callback = (TransactionCallback<Object>) invocation.getArgument(0);
                    org.springframework.transaction.TransactionStatus mockStatus = mock(org.springframework.transaction.TransactionStatus.class);
                    return callback.doInTransaction(mockStatus);
                });
        lenient().doAnswer(invocation -> {
                    Consumer<org.springframework.transaction.TransactionStatus> callback = invocation.getArgument(0);
                    org.springframework.transaction.TransactionStatus mockStatus = mock(org.springframework.transaction.TransactionStatus.class);
                    callback.accept(mockStatus);
                    return null;
                })
                .when(transactionTemplate).executeWithoutResult(any());
        lenient().doReturn(10L).when(service).calculateBackoffDelay(anyInt());
        lenient().doNothing().when(service).sleepForRateLimit(anyLong());
        lenient().when(jobRepository.updateProcessedChunksAndStatus(any(), anyInt(), anyString()))
                .thenReturn(1);

        rateLimitConfig.setMaxRetries(2);
    }

    @Test
    @DisplayName("Scenario 3.1: AI service unavailable triggers failure and reservation release")
    void aiServiceUnavailableShouldFailAndReleaseReservation() {
        Fixture fixture = prepareFixture();
        QuizGenerationJob job = fixture.job();
        GenerateQuizFromDocumentRequest request = fixture.request();
        UUID reservationId = fixture.reservationId();

        doThrow(new AiServiceException("OpenAI service unavailable"))
                .when(service)
                .generateQuestionsFromChunkWithJob(any(DocumentChunk.class), anyMap(), any(Difficulty.class), eq(job.getId()), anyString());

        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(job, request))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("Failed to generate quiz");

        verify(internalBillingService).release(
                eq(reservationId),
                contains("Generation failed"),
                eq(job.getId().toString()),
                eq("quiz:" + job.getId() + ":release")
        );
        verify(eventPublisher, never()).publishEvent(any());

        ArgumentCaptor<QuizGenerationJob> jobCaptor = ArgumentCaptor.forClass(QuizGenerationJob.class);
        verify(jobRepository, atLeastOnce()).save(jobCaptor.capture());
        QuizGenerationJob finalState = jobCaptor.getAllValues().get(jobCaptor.getAllValues().size() - 1);
        assertThat(finalState.getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(finalState.getBillingState()).isEqualTo(BillingState.RELEASED);
    }

    @Test
    @DisplayName("Terminal cancellation wins and a late generation worker returns cleanly")
    void terminalCancellationWinsAndLateWorkerReturnsCleanly() {
        Fixture fixture = prepareFixture();
        QuizGenerationJob job = fixture.job();
        List<GenerationStatus> persistedStatuses = new ArrayList<>();
        when(jobRepository.save(any())).thenAnswer(invocation -> {
            QuizGenerationJob savedJob = invocation.getArgument(0);
            persistedStatuses.add(savedJob.getStatus());
            return savedJob;
        });
        doAnswer(invocation -> {
            job.setStatus(GenerationStatus.CANCELLED);
            throw new AiServiceException("late worker failure after cancellation");
        }).when(service).generateQuestionsFromChunkWithJob(
                any(DocumentChunk.class), anyMap(), any(Difficulty.class), eq(job.getId()), anyString());

        assertThatCode(() -> service.generateQuizFromDocumentAsync(job, fixture.request()))
                .doesNotThrowAnyException();

        assertThat(job.getStatus()).isEqualTo(GenerationStatus.CANCELLED);
        assertThat(job.getBillingState()).isEqualTo(BillingState.RESERVED);
        assertThat(persistedStatuses).doesNotContain(GenerationStatus.FAILED);
        verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("Scenario 3.2: rate limiting retries and fails cleanly when exhausted")
    void rateLimitingRetriesThenFails() {
        rateLimitConfig.setMaxRetries(3);
        
        // Phase 3: StructuredAiClient handles retries internally and throws after exhaustion
        when(structuredAiClient.generateQuestions(any()))
                .thenThrow(new AiServiceException("Rate limit exceeded after 3 attempts"));

        String chunkContent = "This chunk contains enough text to simulate realistic generation input." + "x".repeat(400);

        assertThatThrownBy(() -> service.generateQuestionsByType(chunkContent, QuestionType.MCQ_SINGLE, 1, Difficulty.MEDIUM))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("Failed to generate questions");

        // Phase 3: Rate limit retries handled by StructuredAiClient (not service)
        // Service no longer calls sleepForRateLimit directly - that's in StructuredAiClient
        clearInvocations(service);
        reset(structuredAiClient);

        Fixture fixture = prepareFixture();
        QuizGenerationJob job = fixture.job();
        GenerateQuizFromDocumentRequest request = fixture.request();
        UUID reservationId = fixture.reservationId();

        doThrow(new AiServiceException("Rate limit exceeded after retries"))
                .when(service)
                .generateQuestionsFromChunkWithJob(any(DocumentChunk.class), anyMap(), any(Difficulty.class), eq(job.getId()), anyString());

        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(job, request))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("Failed to generate quiz");

        verify(internalBillingService).release(
                eq(reservationId),
                contains("Generation failed"),
                eq(job.getId().toString()),
                eq("quiz:" + job.getId() + ":release")
        );
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("Scenario 3.3: parsing failures bubble up and release reservation")
    void parsingFailurePropagatesAndReleasesReservation() {
        Fixture fixture = prepareFixture();
        QuizGenerationJob job = fixture.job();
        GenerateQuizFromDocumentRequest request = fixture.request();
        UUID reservationId = fixture.reservationId();

        when(structuredAiClient.generateQuestions(any()))
                .thenThrow(new AiServiceException(
                        "Failed to parse AI response after retries",
                        new AIResponseParseException("invalid json")
                ));

        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(job, request))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("Failed to generate quiz");

        verify(internalBillingService).release(
                eq(reservationId),
                contains("Generation failed"),
                eq(job.getId().toString()),
                eq("quiz:" + job.getId() + ":release")
        );
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("Scenario 3.4: empty AI response marks job failed and releases tokens")
    void emptyResponseTriggersFailure() {
        Fixture fixture = prepareFixture();
        QuizGenerationJob job = fixture.job();
        GenerateQuizFromDocumentRequest request = fixture.request();
        UUID reservationId = fixture.reservationId();

        when(structuredAiClient.generateQuestions(any())).thenReturn(null);

        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(job, request))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("Failed to generate quiz");

        verify(internalBillingService).release(
                eq(reservationId),
                contains("Generation failed"),
                eq(job.getId().toString()),
                eq("quiz:" + job.getId() + ":release")
        );
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("All-low-confidence provider output fails generation and releases the reservation")
    void allLowConfidenceOutputFailsAndReleasesReservation() {
        Fixture fixture = prepareFixture();
        StructuredQuestion lowConfidence = structuredQuestion("Low-confidence output");
        lowConfidence.setConfidence(0.69);
        when(structuredAiClient.generateQuestions(any())).thenReturn(
                StructuredQuestionResponse.builder()
                        .questions(List.of(lowConfidence))
                        .warnings(List.of())
                        .build()
        );

        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(
                fixture.job(), fixture.request()))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("Failed to generate quiz");

        verify(structuredAiClient, times(5)).generateQuestions(any());
        verify(internalBillingService).release(
                eq(fixture.reservationId()),
                contains("Generation failed"),
                eq(fixture.job().getId().toString()),
                eq("quiz:" + fixture.job().getId() + ":release")
        );
        verify(eventPublisher, never()).publishEvent(isA(QuizGenerationCompletedEvent.class));
        assertThat(fixture.job().getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(fixture.job().getBillingState()).isEqualTo(BillingState.RELEASED);
    }

    @Test
    @DisplayName("Two-chunk coverage uses the full target and exact eighty percent releases the reservation")
    void exactThresholdCoverageFailsAndReleasesReservation() {
        Fixture fixture = prepareFixture(5, 2);
        fixture.document().getChunks().forEach(chunk -> chunk.setContent("x".repeat(150)));
        doAnswer(invocation -> {
            DocumentChunk chunk = invocation.getArgument(0);
            return CompletableFuture.completedFuture(questions(
                    4,
                    QuestionType.MCQ_SINGLE,
                    Difficulty.MEDIUM,
                    "chunk-" + chunk.getChunkIndex() + "-"
            ));
        })
                .when(service)
                .generateQuestionsFromChunkWithJob(
                        any(DocumentChunk.class), anyMap(), eq(Difficulty.MEDIUM),
                        eq(fixture.job().getId()), eq("en"));

        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(fixture.job(), fixture.request()))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("8/10")
                .hasMessageContaining("does not exceed the required 80% threshold");

        verify(internalBillingService).release(
                eq(fixture.reservationId()),
                contains("Generation failed"),
                eq(fixture.job().getId().toString()),
                eq("quiz:" + fixture.job().getId() + ":release")
        );
        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue()).isInstanceOf(QuizGenerationCoverageReconciledEvent.class);
        QuizGenerationCoverageReconciledEvent coverageEvent =
                (QuizGenerationCoverageReconciledEvent) eventCaptor.getValue();
        assertThat(coverageEvent.getCoverage().outcome())
                .isEqualTo(GenerationCoverageOutcome.FAILED_THRESHOLD);
        assertThat(coverageEvent.getCoverage().requestedTotal()).isEqualTo(10);
        assertThat(coverageEvent.getCoverage().acceptedTotal()).isEqualTo(8);
        assertThat(coverageEvent.getCoverage().types()).singleElement().satisfies(type -> {
            assertThat(type.questionType()).isEqualTo(QuestionType.MCQ_SINGLE);
            assertThat(type.missing()).isEqualTo(2);
        });
        verify(eventPublisher, never()).publishEvent(isA(QuizGenerationCompletedEvent.class));
        assertThat(fixture.job().getStatus()).isEqualTo(GenerationStatus.FAILED);
        assertThat(fixture.job().getBillingState()).isEqualTo(BillingState.RELEASED);
    }

    @Test
    @DisplayName("Repeated generated questions cannot turn exact eighty percent into a successful quiz")
    void repeatedQuestionsCannotCrossCoverageThreshold() {
        Fixture fixture = prepareFixture(10);
        fixture.document().getChunks().get(0).setContent("x".repeat(150));
        List<Question> generated = new ArrayList<>(questions(
                8, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM));
        generated.add(question(
                QuestionType.MCQ_SINGLE,
                Difficulty.MEDIUM,
                "Question 0"
        ));
        doReturn(CompletableFuture.completedFuture(generated))
                .when(service)
                .generateQuestionsFromChunkWithJob(
                        any(DocumentChunk.class), anyMap(), eq(Difficulty.MEDIUM),
                        eq(fixture.job().getId()), eq("en"));

        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(fixture.job(), fixture.request()))
                .isInstanceOf(AiServiceException.class)
                .hasMessageContaining("8/10")
                .hasMessageContaining("does not exceed the required 80% threshold");

        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        QuizGenerationCoverageReconciledEvent coverageEvent =
                (QuizGenerationCoverageReconciledEvent) eventCaptor.getValue();
        assertThat(coverageEvent.getCoverage().acceptedTotal()).isEqualTo(8);
        assertThat(coverageEvent.getCoverage().discardedTotal()).isEqualTo(1);
        assertThat(coverageEvent.getCoverage().outcome())
                .isEqualTo(GenerationCoverageOutcome.FAILED_THRESHOLD);
        verify(eventPublisher, never()).publishEvent(isA(QuizGenerationCompletedEvent.class));
        verify(internalBillingService).release(
                eq(fixture.reservationId()),
                contains("Generation failed"),
                eq(fixture.job().getId().toString()),
                eq("quiz:" + fixture.job().getId() + ":release")
        );
    }

    @Test
    @DisplayName("Redistribution closes a duplicate shortfall only with newly distinct questions")
    void redistributionClosesDuplicateShortfallOnlyWithDistinctQuestions() {
        Fixture fixture = prepareFixture(10);
        List<Question> generated = new ArrayList<>(questions(
                8, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM));
        generated.add(question(
                QuestionType.MCQ_SINGLE,
                Difficulty.MEDIUM,
                "Question 0"
        ));
        doReturn(CompletableFuture.completedFuture(generated))
                .when(service)
                .generateQuestionsFromChunkWithJob(
                        any(DocumentChunk.class), anyMap(), eq(Difficulty.MEDIUM),
                        eq(fixture.job().getId()), eq("en"));
        when(structuredAiClient.generateQuestions(any())).thenReturn(StructuredQuestionResponse.builder()
                .questions(List.of(
                        structuredQuestion("Question 0"),
                        structuredQuestion("New redistributed question")
                ))
                .build());

        service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());

        verify(structuredAiClient).generateQuestions(argThat(request ->
                request.getQuestionType() == QuestionType.MCQ_SINGLE
                        && request.getQuestionCount() == 2
                        && request.getDifficulty() == Difficulty.MEDIUM));
        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher, times(2)).publishEvent(eventCaptor.capture());
        QuizGenerationCoverageReconciledEvent coverageEvent =
                (QuizGenerationCoverageReconciledEvent) eventCaptor.getAllValues().get(0);
        assertThat(coverageEvent.getCoverage().outcome()).isEqualTo(GenerationCoverageOutcome.PARTIAL);
        assertThat(coverageEvent.getCoverage().acceptedTotal()).isEqualTo(9);
        assertThat(coverageEvent.getCoverage().discardedTotal()).isEqualTo(2);

        QuizGenerationCompletedEvent completedEvent =
                (QuizGenerationCompletedEvent) eventCaptor.getAllValues().get(1);
        assertThat(completedEvent.getAllQuestions())
                .extracting(Question::getQuestionText)
                .containsExactly(
                        "Question 0",
                        "Question 1",
                        "Question 2",
                        "Question 3",
                        "Question 4",
                        "Question 5",
                        "Question 6",
                        "Question 7",
                        "New redistributed question"
                );
        verify(internalBillingService, never()).release(
                eq(fixture.reservationId()), anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"mixed", "duplicates"})
    void weakerRetryKeepsNineDistinctQuestionsAndRequestsOnlyOneReplacement(String retry) {
        var fixture = prepareFixture(10);
        List<Integer> counts = new ArrayList<>();
        ChatClient client = ChatClient.create(prompt -> {
            String user = prompt.getInstructions().stream().filter(UserMessage.class::isInstance)
                    .findFirst().orElseThrow().getText();
            var count = java.util.regex.Pattern.compile("Generate exactly (\\d+) MCQ_SINGLE").matcher(user);
            assertThat(count.find()).isTrue();
            counts.add(Integer.parseInt(count.group(1)));
            var response = objectMapper.createObjectNode();
            var items = response.putArray("questions");
            int attempt = counts.size();
            int size = attempt == 1 ? 9 : counts.get(attempt - 1);
            for (int i = 0; i < size; i++) {
                String stem = switch (attempt) {
                    case 1 -> "Retained question " + i;
                    case 2 -> "duplicates".equals(retry) ? "Repeated question" : "Second question " + i;
                    case 3 -> "Replacement question " + i;
                    default -> throw new AssertionError("Unexpected provider dispatch");
                };
                var item = items.addObject().put("questionText", stem).put("type", "MCQ_SINGLE")
                        .put("difficulty", "MEDIUM").put("confidence", 0.95)
                        .put("hint", "Use the supplied facts.").put("explanation", "The first option is correct.");
                var choices = item.putObject("content").putArray("options");
                for (int choice = 0; choice < 4; choice++) {
                    choices.addObject().put("id", "abcd".substring(choice, choice + 1))
                            .put("text", "Answer " + choice).put("correct", choice == 0);
                }
                if (attempt == 2 && i > 0 && "mixed".equals(retry)) {
                    if (i % 2 == 0) item.put("hint", 42);
                    else ((ObjectNode) choices.get(1)).put("correct", true);
                }
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(response.toString()))));
        });
        var prompts = new PromptTemplateServiceImpl(new DefaultResourceLoader());
        var structured = new SpringAiStructuredClient(client, new QuestionSchemaRegistry(objectMapper), prompts,
                objectMapper, rateLimitConfig);
        ReflectionTestUtils.setField(structured, "maxCompletionTokens", 16000);
        var validator = new QuestionContentValidationServiceImpl(new QuestionHandlerFactory(List.of(new McqSingleHandler())));
        var generator = new AiQuizGenerationServiceImpl(client, documentRepository, prompts, questionResponseParser,
                jobRepository, userRepository, objectMapper, eventPublisher, rateLimitConfig, internalBillingService,
                transactionTemplate, structured, new QuestionContentShuffler(objectMapper), validator,
                providerUsageService, DirectAiProviderTaskScheduler.INSTANCE);

        generator.generateQuizFromDocumentAsync(fixture.job(), fixture.request());

        assertThat(counts).containsExactly(10, 10, 1);
        var coverage = ArgumentCaptor.forClass(QuizGenerationCoverageReconciledEvent.class);
        verify(eventPublisher).publishEvent(coverage.capture());
        assertThat(coverage.getValue().getCoverage().outcome()).isEqualTo(GenerationCoverageOutcome.COMPLETE);
        assertThat(coverage.getValue().getCoverage().acceptedTotal()).isEqualTo(10);
        assertThat(coverage.getValue().getCoverage().discardedTotal()).isZero();
        var completed = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
        verify(eventPublisher).publishEvent(completed.capture());
        assertThat(completed.getValue().getAllQuestions()).extracting(Question::getQuestionText)
                .containsExactly("Retained question 0", "Retained question 1", "Retained question 2",
                        "Retained question 3", "Retained question 4", "Retained question 5",
                        "Retained question 6", "Retained question 7", "Retained question 8", "Replacement question 0");
        verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "tie", "reduced", "exhausted"})
    void preservesEarlierOutputWhenFallbackEndsWithoutImprovement(String ending) {
        var fixture = prepareFixture(4);
        var calls = new ArrayList<Integer>();
        var first = List.of(candidate("Original question A"), candidate("Original question B"),
                candidate("Original question C"));
        when(structuredAiClient.generateQuestions(any())).thenAnswer(call -> {
            StructuredQuestionRequest request = call.getArgument(0);
            assertThat(request.getProviderAttemptBudget().tryAcquire()).isTrue();
            calls.add(request.getQuestionCount());
            if (calls.size() == 1) return StructuredQuestionResponse.builder().questions(first).build();
            if ("exhausted".equals(ending) || ("reduced".equals(ending) && calls.size() < 4)) {
                throw new AiServiceException("Provider unavailable");
            }
            var questions = "tie".equals(ending)
                    ? List.of(candidate("Later question A"), candidate("Later question B"), candidate("Later question C"))
                    : List.of(candidate("Later question A"));
            return StructuredQuestionResponse.builder().questions(questions).build();
        });

        var selected = service.generateQuestionsFromChunk(fixture.document().getChunks().get(0),
                fixture.request().questionsPerType(), Difficulty.MEDIUM).join();

        assertThat(selected).extracting(Question::getQuestionText)
                .containsExactly("Original question A", "Original question B", "Original question C");
        assertThat(calls).containsExactlyElementsOf(switch (ending) {
            case "exhausted" -> List.of(4, 4, 4, 2, 2);
            case "reduced" -> List.of(4, 4, 4, 2);
            default -> List.of(4, 4, 4);
        });
    }

    @Test
    void interruptedRetryFreezesTheMostDistinctAttempt() {
        var fixture = prepareFixture(5);
        var buffer = new ChunkGenerationBuffer();
        var first = List.of(candidate("Original question A"), candidate("Original question B"));
        var repeated = List.of(candidate("Same question"), candidate("SAME  QUESTION"), candidate("Same question"));
        when(structuredAiClient.generateQuestions(any()))
                .thenReturn(StructuredQuestionResponse.builder().questions(first).build())
                .thenReturn(StructuredQuestionResponse.builder().questions(repeated).build())
                .thenThrow(new GenerationDeadlineExceededException());

        assertThatThrownBy(() -> buffer.submit(() -> service.generateQuestionsFromChunk(
                fixture.document().getChunks().get(0), fixture.request().questionsPerType(), Difficulty.MEDIUM)).join())
                .hasCauseInstanceOf(GenerationDeadlineExceededException.class);
        assertThat(buffer.freeze()).extracting(Question::getQuestionText)
                .containsExactly("Original question A", "Original question B");
        verify(structuredAiClient, times(3)).generateQuestions(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"equal", "larger", "disjoint", "deadline"})
    void choosesOneAttemptAgainstEarlierSourceIndexesRegardlessOfCompletionOrder(String scenario) throws Exception {
        var fixture = prepareFixture(5, 9);
        var request = new GenerateQuizFromDocumentRequest(fixture.document().getId(),
                QuizScope.SPECIFIC_CHUNKS, List.of(5, 8), null, null, "Overlapping chapters",
                null, fixture.request().questionsPerType(), Difficulty.MEDIUM, 2, null, List.of());
        var tasks = new LinkedBlockingQueue<Runnable>();
        AiProviderTaskScheduler scheduler = new AiProviderTaskScheduler() {
            @Override
            public <T> CompletableFuture<T> submit(Supplier<T> task) {
                return CompletableFuture.supplyAsync(task, tasks::add);
            }
        };
        var generator = new AiQuizGenerationServiceImpl(chatClient, documentRepository, promptTemplateService,
                questionResponseParser, jobRepository, userRepository, objectMapper, eventPublisher, rateLimitConfig,
                internalBillingService, transactionTemplate, structuredAiClient, new QuestionContentShuffler(objectMapper),
                new QuestionContentValidationServiceImpl(new QuestionHandlerFactory(List.of(new McqSingleHandler()))),
                providerUsageService, scheduler);
        Clock clock = mock(Clock.class);
        Instant start = Instant.parse("2026-10-20T12:00:00Z");
        Instant cutoff = start.plusSeconds(300);
        when(clock.instant()).thenReturn(start);
        boolean deadline = scenario.equals("deadline");
        List<String> calls = new ArrayList<>();
        when(structuredAiClient.generateQuestions(any())).thenAnswer(call -> {
            StructuredQuestionRequest prompt = call.getArgument(0);
            int index = prompt.getChunkIndex();
            int count = prompt.getQuestionCount();
            calls.add(index + "/" + count);
            if (count < 5) return overlappingBatch(count == 1 ? "A" : "AB", 0);
            if (index == 5) return overlappingBatch("ABCDE", 0);
            long attempt = calls.stream().filter("8/5"::equals).count();
            if (attempt == 1) return overlappingBatch(switch (scenario) {
                case "larger" -> "FGHI";
                case "disjoint" -> "FGJA";
                default -> "FGHA";
            }, 0);
            if (attempt == 2) {
                if (scenario.equals("larger")) return overlappingBatch("FGHAB", 0);
                return overlappingBatch("FGHI", deadline ? 0 : 1);
            }
            when(clock.instant()).thenReturn(cutoff);
            return overlappingBatch("JKLMN", 0);
        });

        var running = CompletableFuture.runAsync(() -> ProviderDeadline.within(new ProviderDeadline(cutoff, clock), () -> {
            generator.generateQuizFromDocumentAsync(fixture.job(), request);
            return null;
        }));
        // Both submissions must be available before either task runs. Finish section 8 first
        // except at the deadline, where section 8 must be interrupted after its second response.
        var five = tasks.poll(5, TimeUnit.SECONDS);
        var eight = tasks.poll(5, TimeUnit.SECONDS);
        assertThat(five).isNotNull();
        assertThat(eight).isNotNull();
        if (deadline) {
            five.run();
            eight.run();
        } else {
            eight.run();
            five.run();
        }
        running.get(5, TimeUnit.SECONDS);

        assertThat(calls).containsExactlyElementsOf(deadline
                ? List.of("5/5", "8/5", "8/5", "8/5")
                : List.of("8/5", "8/5", "5/5", "5/1", "8/1"));
        var coverage = ArgumentCaptor.forClass(QuizGenerationCoverageReconciledEvent.class);
        verify(eventPublisher).publishEvent(coverage.capture());
        var result = coverage.getValue().getCoverage();
        assertThat(result.outcome()).isEqualTo(GenerationCoverageOutcome.PARTIAL);
        assertThat(result.acceptedTotal()).isEqualTo(9);
        assertThat(result.missingTotal()).isOne();
        assertThat(result.discardedTotal()).isEqualTo(deadline ? 0 : 2);
        var completed = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
        verify(eventPublisher).publishEvent(completed.capture());
        var bySource = completed.getValue().getChunkQuestions();
        assertThat(bySource).containsOnlyKeys(5, 8);
        assertThat(bySource.get(5)).extracting(Question::getQuestionText)
                .containsExactly("Question A", "Question B", "Question C", "Question D", "Question E");
        assertThat(bySource.get(8)).extracting(Question::getQuestionText)
                .containsExactly("Question F", "Question G", "Question H", "Question I");
        verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
    }

    private StructuredQuestionResponse overlappingBatch(String letters, int rejected) {
        return StructuredQuestionResponse.builder().rejectedItems(rejected).schemaValid(rejected == 0)
                .questions(letters.chars().mapToObj(letter -> candidate("Question " + (char) letter)).toList()).build();
    }

    @Test
    void redistributionRanksAttemptsByQuestionsNewToTheJob() {
        var fixture = prepareFixture(10);
        var first = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> candidate("Original question " + i)).toList();
        when(structuredAiClient.generateQuestions(any()))
                .thenReturn(StructuredQuestionResponse.builder().questions(first).rejectedItems(2).build())
                .thenReturn(StructuredQuestionResponse.builder().questions(List.of(candidate("New question"))).build())
                .thenReturn(StructuredQuestionResponse.builder()
                        .questions(List.of(candidate("Original question 0"), candidate("Original question 1"))).build());

        service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());

        var requests = ArgumentCaptor.forClass(StructuredQuestionRequest.class);
        verify(structuredAiClient, times(3)).generateQuestions(requests.capture());
        assertThat(requests.getAllValues()).extracting(StructuredQuestionRequest::getQuestionCount)
                .containsExactly(10, 2, 2);
        var coverage = ArgumentCaptor.forClass(QuizGenerationCoverageReconciledEvent.class);
        verify(eventPublisher).publishEvent(coverage.capture());
        assertThat(coverage.getValue().getCoverage().outcome()).isEqualTo(GenerationCoverageOutcome.PARTIAL);
        assertThat(coverage.getValue().getCoverage().acceptedTotal()).isEqualTo(9);
        var completed = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
        verify(eventPublisher).publishEvent(completed.capture());
        assertThat(completed.getValue().getAllQuestions()).extracting(Question::getQuestionText)
                .hasSize(9).containsOnlyOnce("New question");
    }

    @Test
    void oneRejectedItemPreservesTheOtherNineAndRequestsOnlyOneReplacement() {
        var fixture = prepareFixture(10);
        var retained = java.util.stream.IntStream.range(0, 9)
                .mapToObj(index -> candidate("Retained question " + index)).toList();
        when(structuredAiClient.generateQuestions(any())).thenReturn(
                StructuredQuestionResponse.builder().questions(retained).rejectedItems(1).schemaValid(false).build(),
                StructuredQuestionResponse.builder().questions(List.of(candidate("Replacement question"))).build());

        service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());

        var requests = ArgumentCaptor.forClass(StructuredQuestionRequest.class);
        verify(structuredAiClient, times(2)).generateQuestions(requests.capture());
        assertThat(requests.getAllValues()).extracting(StructuredQuestionRequest::getQuestionCount)
                .containsExactly(10, 1);
        var completed = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
        verify(eventPublisher).publishEvent(completed.capture());
        assertThat(completed.getValue().getAllQuestions()).extracting(Question::getQuestionText)
                .containsExactly("Retained question 0", "Retained question 1", "Retained question 2",
                        "Retained question 3", "Retained question 4", "Retained question 5",
                        "Retained question 6", "Retained question 7", "Retained question 8", "Replacement question");
    }

    private StructuredQuestion candidate(String stem) {
        return StructuredQuestion.builder().questionText(stem).type(QuestionType.MCQ_SINGLE)
                .difficulty(Difficulty.MEDIUM).hint("Use the supplied facts.").explanation("The first option is correct.")
                .content("""
                        {"options":[{"id":"a","text":"First","correct":true},
                        {"id":"b","text":"Second","correct":false},{"id":"c","text":"Third","correct":false},
                        {"id":"d","text":"Fourth","correct":false}]}
                        """).confidence(0.95).build();
    }

    @Test
    void ambiguousSourceIndexesCannotOverwriteWorkOrPublishAQuiz() {
        var fixture = prepareFixture(5, 2);
        fixture.document().getChunks().get(1).setChunkIndex(0);
        assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(fixture.job(), fixture.request()))
                .hasMessageContaining("ambiguous source chunk index");
        verifyNoInteractions(structuredAiClient, eventPublisher);
        assertThat(fixture.job().getBillingState()).isEqualTo(BillingState.RELEASED);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"5,8", "0,1"})
    void redistributeOnlyTheUniqueDeficitFromSelectedChunks(int first, int second) {
        Fixture fixture = prepareFixture(5, 9);
        fixture.document().getChunks().forEach(chunk ->
                chunk.setContent("Source " + chunk.getChunkIndex() + " " + "x".repeat(250)));
        var request = new GenerateQuizFromDocumentRequest(fixture.document().getId(),
                QuizScope.SPECIFIC_CHUNKS, List.of(first, second), null, null, "Selected sources",
                null, fixture.request().questionsPerType(), Difficulty.MEDIUM, 2, null, List.of());
        var calls = new ArrayList<String>();
        when(structuredAiClient.generateQuestions(any())).thenAnswer(call -> {
            StructuredQuestionRequest prompt = call.getArgument(0);
            String source = prompt.getChunkContent().split(" ")[1];
            assertThat(prompt.getChunkIndex()).isEqualTo(Integer.parseInt(source));
            calls.add(source + "/" + prompt.getQuestionCount());
            List<String> stems = switch (prompt.getQuestionCount()) {
                case 5 -> List.of("First question " + source, "Second question " + source,
                        "Third question " + source, "Fourth question " + source, "First question " + source);
                case 2 -> List.of("First question " + first, "Additional question A");
                case 1 -> List.of("Additional question B");
                default -> throw new AssertionError("Unexpected deficit");
            };
            return StructuredQuestionResponse.builder().questions(stems.stream().map(this::candidate).toList()).build();
        });

        service.generateQuizFromDocumentAsync(fixture.job(), request);

        assertThat(calls).containsExactly(first + "/5", second + "/5", first + "/2", second + "/1");
        var completed = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
        verify(eventPublisher).publishEvent(completed.capture());
        assertThat(completed.getValue().getChunkQuestions()).containsOnlyKeys(first, second);
        assertThat(completed.getValue().getAllQuestions()).hasSize(10)
                .extracting(Question::getQuestionText).doesNotHaveDuplicates()
                .contains("Additional question A", "Additional question B");
    }

    @Test
    @DisplayName("Coverage above eighty percent publishes only accepted questions")
    void aboveThresholdCoveragePublishesAcceptedQuestions() {
        Fixture fixture = prepareFixture(10);
        fixture.document().getChunks().get(0).setContent("x".repeat(150));
        List<Question> generated = questions(9, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM);
        doReturn(CompletableFuture.completedFuture(generated))
                .when(service)
                .generateQuestionsFromChunkWithJob(
                        any(DocumentChunk.class), anyMap(), eq(Difficulty.MEDIUM),
                        eq(fixture.job().getId()), eq("en"));

        service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());

        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher, times(2)).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getAllValues().get(0)).isInstanceOf(QuizGenerationCoverageReconciledEvent.class);
        QuizGenerationCoverageReconciledEvent coverageEvent =
                (QuizGenerationCoverageReconciledEvent) eventCaptor.getAllValues().get(0);
        assertThat(coverageEvent.getCoverage().outcome()).isEqualTo(GenerationCoverageOutcome.PARTIAL);
        assertThat(coverageEvent.getCoverage().acceptedTotal()).isEqualTo(9);
        assertThat(eventCaptor.getAllValues().get(1)).isInstanceOf(QuizGenerationCompletedEvent.class);
        QuizGenerationCompletedEvent completedEvent =
                (QuizGenerationCompletedEvent) eventCaptor.getAllValues().get(1);
        assertThat(completedEvent.getAllQuestions()).hasSize(9);
        assertThat(completedEvent.getChunkQuestions()).containsOnlyKeys(0);
        assertThat(completedEvent.getOriginalRequest()).isSameAs(fixture.request());
        verify(internalBillingService, never()).release(
                eq(fixture.reservationId()), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Exact full coverage preserves the existing successful completion path")
    void exactCoveragePreservesSuccessfulCompletion() {
        Fixture fixture = prepareFixture(3);
        List<Question> generated = questions(3, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM);
        doReturn(CompletableFuture.completedFuture(generated))
                .when(service)
                .generateQuestionsFromChunkWithJob(
                        any(DocumentChunk.class), anyMap(), eq(Difficulty.MEDIUM),
                        eq(fixture.job().getId()), eq("en"));

        service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());

        ArgumentCaptor<ApplicationEvent> eventCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher, times(2)).publishEvent(eventCaptor.capture());
        QuizGenerationCoverageReconciledEvent coverageEvent =
                (QuizGenerationCoverageReconciledEvent) eventCaptor.getAllValues().get(0);
        assertThat(coverageEvent.getCoverage().outcome()).isEqualTo(GenerationCoverageOutcome.COMPLETE);
        assertThat(coverageEvent.getCoverage().missingTotal()).isZero();
        QuizGenerationCompletedEvent completedEvent =
                (QuizGenerationCompletedEvent) eventCaptor.getAllValues().get(1);
        assertThat(completedEvent.getAllQuestions()).hasSize(3);
        assertThat(completedEvent.getChunkQuestions().get(0)).containsExactlyElementsOf(generated);
        verify(internalBillingService, never()).release(
                eq(fixture.reservationId()), anyString(), anyString(), anyString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {80, 81})
    void deadlineUsesExistingStrictCoverageThresholdAndBillingRules(int accepted) {
        Fixture fixture = prepareFixture(10, 10);
        var instant = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-10-20T12:00:00Z"));
        java.time.Clock clock = new java.time.Clock() {
            public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            public java.time.Instant instant() { return instant.get(); }
        };
        doAnswer(call -> {
            int index = ((DocumentChunk) call.getArgument(0)).getChunkIndex();
            int count = Math.max(0, Math.min(10, accepted - index * 10));
            return CompletableFuture.completedFuture(questions(count, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM,
                    "Chunk " + index + " question "));
        }).when(service).generateQuestionsFromChunkWithJob(any(), anyMap(), any(), any(), anyString());
        when(structuredAiClient.generateQuestions(any())).thenAnswer(call -> {
            instant.set(instant.get().plusSeconds(300));
            throw new uk.gegc.quizmaker.features.ai.application.GenerationDeadlineExceededException();
        });
        uk.gegc.quizmaker.features.ai.application.ProviderDeadline.within(
                new uk.gegc.quizmaker.features.ai.application.ProviderDeadline(instant.get().plusSeconds(300), clock), () -> {
                    if (accepted == 81) service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());
                    else assertThatThrownBy(() -> service.generateQuizFromDocumentAsync(fixture.job(), fixture.request()))
                            .isInstanceOf(AiServiceException.class);
                    return null;
                });
        if (accepted == 81) {
            ArgumentCaptor<QuizGenerationCompletedEvent> event = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
            verify(eventPublisher).publishEvent(event.capture());
            assertThat(event.getValue().getChunkQuestions().values().stream().mapToInt(List::size).sum()).isEqualTo(81);
            verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
        } else {
            verify(eventPublisher, never()).publishEvent(any(QuizGenerationCompletedEvent.class));
            String reason = "Generation failed. The time limit was reached before enough questions were ready.";
            assertThat(fixture.job().getErrorMessage()).isEqualTo(reason);
            verify(internalBillingService).release(eq(fixture.reservationId()), eq(reason),
                    eq(fixture.job().getId().toString()), eq("quiz:" + fixture.job().getId() + ":release"));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    @DisplayName("Redistribution retains a validated question when the next attempt reaches the deadline")
    void redistributionRetainsValidatedQuestionWhenNextAttemptReachesDeadline(boolean returnsLateResponse) {
        Fixture fixture = prepareFixture(10, 10);
        var instant = new java.util.concurrent.atomic.AtomicReference<>(java.time.Instant.parse("2026-10-20T12:00:00Z"));
        java.time.Clock clock = new java.time.Clock() {
            public java.time.ZoneId getZone() { return java.time.ZoneOffset.UTC; }
            public java.time.Clock withZone(java.time.ZoneId zone) { return this; }
            public java.time.Instant instant() { return instant.get(); }
        };
        doAnswer(call -> {
            int index = ((DocumentChunk) call.getArgument(0)).getChunkIndex();
            return CompletableFuture.completedFuture(questions(8, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM,
                    "Chunk " + index + " question "));
        }).when(service).generateQuestionsFromChunkWithJob(any(), anyMap(), any(), any(), anyString());
        when(structuredAiClient.generateQuestions(any()))
                .thenReturn(StructuredQuestionResponse.builder()
                        .questions(List.of(structuredQuestion("Validated redistribution question")))
                        .build())
                .thenAnswer(call -> {
                    instant.set(instant.get().plusSeconds(300));
                    if (returnsLateResponse) {
                        return StructuredQuestionResponse.builder()
                                .questions(List.of(structuredQuestion("Late question 1"), structuredQuestion("Late question 2")))
                                .build();
                    }
                    throw new uk.gegc.quizmaker.features.ai.application.GenerationDeadlineExceededException();
                });

        uk.gegc.quizmaker.features.ai.application.ProviderDeadline.within(
                new uk.gegc.quizmaker.features.ai.application.ProviderDeadline(instant.get().plusSeconds(300), clock), () -> {
                    service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());
                    return null;
                });

        verify(structuredAiClient, times(2)).generateQuestions(argThat(request ->
                request.getQuestionType() == QuestionType.MCQ_SINGLE
                        && request.getQuestionCount() == 2
                        && request.getDifficulty() == Difficulty.MEDIUM));
        ArgumentCaptor<QuizGenerationCoverageReconciledEvent> coverageEvent =
                ArgumentCaptor.forClass(QuizGenerationCoverageReconciledEvent.class);
        verify(eventPublisher).publishEvent(coverageEvent.capture());
        assertThat(coverageEvent.getValue().getCoverage().outcome()).isEqualTo(GenerationCoverageOutcome.PARTIAL);
        assertThat(coverageEvent.getValue().getCoverage().acceptedTotal()).isEqualTo(81);
        assertThat(coverageEvent.getValue().getCoverage().discardedTotal()).isZero();
        ArgumentCaptor<QuizGenerationCompletedEvent> completedEvent = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
        verify(eventPublisher).publishEvent(completedEvent.capture());
        assertThat(completedEvent.getValue().getAllQuestions()).hasSize(81)
                .extracting(Question::getQuestionText)
                .containsOnlyOnce("Validated redistribution question")
                .doesNotContain("Late question 1", "Late question 2");
        assertThat(completedEvent.getValue().getChunkQuestions().values().stream().flatMap(List::stream).toList())
                .containsExactlyInAnyOrderElementsOf(completedEvent.getValue().getAllQuestions());
        verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Completed redistribution uses its final response without also appending buffered candidates")
    void completedRedistributionDoesNotAlsoAppendBufferedCandidates() {
        Fixture fixture = prepareFixture(10);
        doReturn(CompletableFuture.completedFuture(questions(8, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM)))
                .when(service).generateQuestionsFromChunkWithJob(any(), anyMap(), any(), any(), anyString());
        when(structuredAiClient.generateQuestions(any()))
                .thenReturn(StructuredQuestionResponse.builder()
                        .questions(List.of(structuredQuestion("Superseded partial response")))
                        .build())
                .thenReturn(StructuredQuestionResponse.builder()
                        .questions(List.of(structuredQuestion("Redistributed question 1"), structuredQuestion("Redistributed question 2")))
                        .build());

        service.generateQuizFromDocumentAsync(fixture.job(), fixture.request());

        verify(structuredAiClient, times(2)).generateQuestions(any());
        ArgumentCaptor<QuizGenerationCoverageReconciledEvent> coverageEvent =
                ArgumentCaptor.forClass(QuizGenerationCoverageReconciledEvent.class);
        verify(eventPublisher).publishEvent(coverageEvent.capture());
        assertThat(coverageEvent.getValue().getCoverage().outcome()).isEqualTo(GenerationCoverageOutcome.COMPLETE);
        assertThat(coverageEvent.getValue().getCoverage().acceptedTotal()).isEqualTo(10);
        assertThat(coverageEvent.getValue().getCoverage().discardedTotal()).isZero();
        ArgumentCaptor<QuizGenerationCompletedEvent> completedEvent = ArgumentCaptor.forClass(QuizGenerationCompletedEvent.class);
        verify(eventPublisher).publishEvent(completedEvent.capture());
        assertThat(completedEvent.getValue().getAllQuestions()).hasSize(10)
                .extracting(Question::getQuestionText)
                .containsOnlyOnce("Redistributed question 1", "Redistributed question 2")
                .doesNotContain("Superseded partial response");
        verify(internalBillingService, never()).release(any(), anyString(), anyString(), anyString());
    }

    @Test void completedLaterChunkReplenishesTheTwoChunkWindowWhileFirstIsBlocked() throws Exception {
        Fixture fixture = prepareFixture(1, 3);
        List<CompletableFuture<List<Question>>> futures = List.of(new CompletableFuture<>(), new CompletableFuture<>(), new CompletableFuture<>());
        var firstTwo = new java.util.concurrent.CountDownLatch(2);
        var third = new java.util.concurrent.CountDownLatch(1);
        doAnswer(call -> {
            int index = ((DocumentChunk) call.getArgument(0)).getChunkIndex();
            if (index < 2) firstTwo.countDown(); else third.countDown();
            return futures.get(index);
        }).when(service).generateQuestionsFromChunkWithJob(any(), anyMap(), any(), any(), anyString());
        var running = CompletableFuture.runAsync(() -> service.generateQuizFromDocumentAsync(fixture.job(), fixture.request()));
        try {
            assertThat(firstTwo.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(third.getCount()).isEqualTo(1);
            futures.get(1).complete(questions(1, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM, "Second "));
            assertThat(third.await(2, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(futures.get(0)).isNotDone();
            futures.get(2).complete(questions(1, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM, "Third "));
            futures.get(0).complete(questions(1, QuestionType.MCQ_SINGLE, Difficulty.MEDIUM, "First "));
            running.get(2, java.util.concurrent.TimeUnit.SECONDS);
            verify(eventPublisher).publishEvent(any(QuizGenerationCompletedEvent.class));
        } finally {
            futures.forEach(future -> future.complete(List.of()));
            running.get(2, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private Fixture prepareFixture() {
        return prepareFixture(2);
    }

    private Fixture prepareFixture(int requestedQuestionCount) {
        return prepareFixture(requestedQuestionCount, 1);
    }

    private Fixture prepareFixture(int requestedQuestionCount, int chunkCount) {
        UUID jobId = UUID.randomUUID();
        UUID documentId = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();

        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername("test-user");
        user.setEmail("test-user@example.com");
        user.setActive(true);

        QuizGenerationJob job = new QuizGenerationJob();
        job.setId(jobId);
        job.setUser(user);
        job.setDocumentId(documentId);
        job.setStatus(GenerationStatus.PENDING);
        job.setBillingReservationId(reservationId);
        job.setBillingState(BillingState.RESERVED);
        job.setBillingEstimatedTokens(200L);
        job.setReservationExpiresAt(LocalDateTime.now().plusMinutes(15));

        Document document = new Document();
        document.setId(documentId);
        document.setUploadedBy(user);
        document.setStatus(Document.DocumentStatus.PROCESSED);
        document.setOriginalFilename("sample.pdf");
        document.setContentType("application/pdf");
        document.setFileSize(1024L);
        document.setFilePath("/tmp/sample.pdf");
        document.setUploadedAt(LocalDateTime.now());
        document.setProcessedAt(LocalDateTime.now());
        document.setChunks(new ArrayList<>());

        for (int chunkIndex = 0; chunkIndex < chunkCount; chunkIndex++) {
            DocumentChunk chunk = new DocumentChunk();
            chunk.setId(UUID.randomUUID());
            chunk.setChunkIndex(chunkIndex);
            chunk.setTitle("Chunk " + chunkIndex);
            chunk.setContent("This chunk contains enough content to allow generation attempts while testing failure paths. "
                    + "x".repeat(600));
            chunk.setStartPage(chunkIndex + 1);
            chunk.setEndPage(chunkIndex + 1);
            chunk.setWordCount(800);
            chunk.setCharacterCount(700);
            chunk.setCreatedAt(LocalDateTime.now());
            chunk.setChunkType(DocumentChunk.ChunkType.SECTION);
            document.getChunks().add(chunk);
        }

        Map<QuestionType, Integer> questionsPerType = Map.of(
                QuestionType.MCQ_SINGLE, requestedQuestionCount);

        GenerateQuizFromDocumentRequest request = new GenerateQuizFromDocumentRequest(
                documentId,
                QuizScope.ENTIRE_DOCUMENT,
                null,
                null,
                null,
                "Failure Scenario Quiz",
                "Exercise failure handling",
                questionsPerType,
                Difficulty.MEDIUM,
                2,
                null,
                List.of()
        );

        when(jobRepository.findAll()).thenReturn(List.of(job));
        when(jobRepository.findById(eq(jobId))).thenAnswer(invocation -> Optional.of(job));
        when(jobRepository.save(any())).thenAnswer(invocation -> (QuizGenerationJob) invocation.getArgument(0));
        when(documentRepository.findByIdWithChunksAndUser(eq(documentId))).thenReturn(Optional.of(document));
        when(internalBillingService.renewReservationLease(user.getId(), reservationId, jobId))
                .thenReturn(new ReservationDto(
                        reservationId,
                        user.getId(),
                        ReservationState.ACTIVE,
                        200L,
                        0L,
                        job.getReservationExpiresAt(),
                        jobId,
                        LocalDateTime.now(),
                        LocalDateTime.now()
                ));
        when(internalBillingService.release(eq(reservationId), anyString(), eq(jobId.toString()), anyString()))
                .thenReturn(new ReleaseResultDto(reservationId, 200L));

        return new Fixture(job, request, reservationId, document);
    }

    private List<Question> questions(int count, QuestionType type, Difficulty difficulty) {
        return questions(count, type, difficulty, "Question ");
    }

    private List<Question> questions(
            int count,
            QuestionType type,
            Difficulty difficulty,
            String questionPrefix
    ) {
        List<Question> questions = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            questions.add(question(type, difficulty, questionPrefix + index));
        }
        return questions;
    }

    private Question question(QuestionType type, Difficulty difficulty, String questionText) {
        Question question = new Question();
        question.setType(type);
        question.setDifficulty(difficulty);
        question.setQuestionText(questionText);
        question.setContent(switch (type) {
            case MCQ_SINGLE -> """
                    {"options":[
                      {"id":"a","text":"Correct","correct":true},
                      {"id":"b","text":"Distractor","correct":false}
                    ]}
                    """;
            case TRUE_FALSE -> "{\"answer\":true}";
            default -> throw new IllegalArgumentException("No valid test fixture for " + type);
        });
        return question;
    }

    private StructuredQuestion structuredQuestion(String questionText) {
        return StructuredQuestion.builder()
                .questionText(questionText)
                .type(QuestionType.MCQ_SINGLE)
                .difficulty(Difficulty.MEDIUM)
                .content("""
                        {"options":[
                          {"id":"generated-correct","text":"Correct","correct":true},
                          {"id":"generated-distractor","text":"Distractor","correct":false}
                        ]}
                        """)
                .confidence(1.0)
                .build();
    }

    private record Fixture(
            QuizGenerationJob job,
            GenerateQuizFromDocumentRequest request,
            UUID reservationId,
            Document document
    ) {
    }
}
