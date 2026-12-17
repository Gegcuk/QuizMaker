package uk.gegc.quizmaker.features.quiz.api;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.multipart.MultipartFile;
import uk.gegc.quizmaker.features.attempt.application.AttemptService;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingService;
import uk.gegc.quizmaker.features.document.application.DocumentValidationService;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromDocumentRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromTextRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.GenerateQuizFromUploadRequest;
import uk.gegc.quizmaker.features.quiz.api.dto.QuizGenerationResponse;
import uk.gegc.quizmaker.features.quiz.application.ModerationService;
import uk.gegc.quizmaker.features.quiz.application.QuizExportService;
import uk.gegc.quizmaker.features.quiz.application.QuizGenerationJobService;
import uk.gegc.quizmaker.features.quiz.application.QuizService;
import uk.gegc.quizmaker.features.quiz.application.imports.QuizImportService;
import uk.gegc.quizmaker.features.quiz.config.QuizImportProperties;
import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.repository.QuizGenerationJobRepository;
import uk.gegc.quizmaker.features.quiz.infra.ExportMediaTypeResolver;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;
import uk.gegc.quizmaker.shared.rate_limit.RateLimitService;
import uk.gegc.quizmaker.shared.util.TrustedProxyUtil;
import uk.gegc.quizmaker.shared.validation.GenerationLanguagePolicy;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(QuizController.class)
@DisplayName("Quiz generation request validation")
class QuizControllerGenerateFromUploadValidationTest {

    private static final String USERNAME = "upload-author";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private QuizService quizService;

    @MockitoBean
    private AttemptService attemptService;

    @MockitoBean
    private DocumentProcessingService documentProcessingService;

    @MockitoBean
    private DocumentValidationService documentValidationService;

    @MockitoBean
    private QuizGenerationJobService quizGenerationJobService;

    @MockitoBean
    private QuizGenerationJobRepository quizGenerationJobRepository;

    @MockitoBean
    private RateLimitService rateLimitService;

    @MockitoBean
    private TrustedProxyUtil trustedProxyUtil;

    @MockitoBean
    private ModerationService moderationService;

    @MockitoBean
    private UserRepository userRepository;

    @MockitoBean
    private QuizExportService quizExportService;

    @MockitoBean
    private ExportMediaTypeResolver exportMediaTypeResolver;

    @MockitoBean
    private QuizImportService quizImportService;

    @MockitoBean
    private QuizImportProperties quizImportProperties;

    @ParameterizedTest(name = "maxChunkSize={0}")
    @ValueSource(ints = {999, 100001})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Rejects out-of-contract chunk sizes before any upload processing")
    void rejectsOutOfContractChunkSizesBeforeMethodBody(int maxChunkSize) throws Exception {
        mockMvc.perform(uploadRequest().param("maxChunkSize", Integer.toString(maxChunkSize)))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(documentValidationService, rateLimitService, quizService);
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Rejects malformed chunk size before any upload processing")
    void rejectsMalformedChunkSizeBeforeMethodBody() throws Exception {
        mockMvc.perform(uploadRequest().param("maxChunkSize", "not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400));

        verifyNoInteractions(documentValidationService, rateLimitService, quizService);
    }

    @ParameterizedTest(name = "maxChunkSize={0}")
    @ValueSource(ints = {1000, 100000})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Accepts the documented minimum and maximum chunk sizes")
    void acceptsDocumentedChunkSizeBoundaries(int maxChunkSize) throws Exception {
        stubGenerationResponse();

        mockMvc.perform(uploadRequest().param("maxChunkSize", Integer.toString(maxChunkSize)))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PROCESSING"));

        var requestCaptor = ArgumentCaptor.forClass(GenerateQuizFromUploadRequest.class);
        verify(documentValidationService).validateFileUpload(any(MultipartFile.class), isNull(), eq(maxChunkSize));
        verify(quizService).generateQuizFromUpload(
                eq(USERNAME), any(MultipartFile.class), requestCaptor.capture(), isNull());
        assertThat(requestCaptor.getValue().maxChunkSize()).isEqualTo(maxChunkSize);
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Applies the existing 100000-character default when chunk size is omitted")
    void omittedChunkSizeUsesExistingDefault() throws Exception {
        stubGenerationResponse();

        mockMvc.perform(uploadRequest())
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PROCESSING"));

        var requestCaptor = ArgumentCaptor.forClass(GenerateQuizFromUploadRequest.class);
        verify(documentValidationService).validateFileUpload(any(MultipartFile.class), isNull(), isNull());
        verify(quizService).generateQuizFromUpload(
                eq(USERNAME), any(MultipartFile.class), requestCaptor.capture(), isNull());
        assertThat(requestCaptor.getValue().maxChunkSize()).isEqualTo(100000);
        assertThat(requestCaptor.getValue().language()).isEqualTo("en");
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Defaults omitted document language to English")
    void defaultsOmittedDocumentLanguageToEnglish() throws Exception {
        when(quizService.startQuizGeneration(
                anyString(), any(GenerateQuizFromDocumentRequest.class), isNull()))
                .thenReturn(generationResponse());
        String requestBody = """
                {
                  "documentId": "%s",
                  "questionsPerType": {"MCQ_SINGLE": 1},
                  "difficulty": "MEDIUM"
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(post("/api/v1/quizzes/generate-from-document")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
                        .with(csrf()))
                .andExpect(status().isAccepted());

        var requestCaptor = ArgumentCaptor.forClass(GenerateQuizFromDocumentRequest.class);
        verify(quizService).startQuizGeneration(eq(USERNAME), requestCaptor.capture(), isNull());
        assertThat(requestCaptor.getValue().language()).isEqualTo("en");
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Defaults omitted text language to English")
    void defaultsOmittedTextLanguageToEnglish() throws Exception {
        when(quizService.generateQuizFromText(
                anyString(), any(GenerateQuizFromTextRequest.class), isNull()))
                .thenReturn(generationResponse());
        String requestBody = """
                {
                  "text": "A valid local text fixture for default language validation.",
                  "questionsPerType": {"MCQ_SINGLE": 1},
                  "difficulty": "MEDIUM"
                }
                """;

        mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
                        .with(csrf()))
                .andExpect(status().isAccepted());

        var requestCaptor = ArgumentCaptor.forClass(GenerateQuizFromTextRequest.class);
        verify(quizService).generateQuizFromText(eq(USERNAME), requestCaptor.capture(), isNull());
        assertThat(requestCaptor.getValue().language()).isEqualTo("en");
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Rejects invalid document language before rate limiting or generation")
    void rejectsInvalidDocumentLanguageBeforeDispatch() throws Exception {
        String invalidLanguage = "EN";
        String requestBody = """
                {
                  "documentId": "%s",
                  "questionsPerType": {"MCQ_SINGLE": 1},
                  "difficulty": "MEDIUM",
                  "language": "%s"
                }
                """.formatted(UUID.randomUUID(), invalidLanguage);

        String responseBody = mockMvc.perform(post("/api/v1/quizzes/generate-from-document")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value(GenerationLanguagePolicy.INVALID_LANGUAGE_MESSAGE))
                .andReturn().getResponse().getContentAsString();

        assertThat(responseBody).doesNotContain(invalidLanguage);
        verifyNoInteractions(documentValidationService, rateLimitService, quizService);
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Rejects invalid text language before rate limiting or generation")
    void rejectsInvalidTextLanguageBeforeDispatch() throws Exception {
        String invalidLanguage = "en-US";
        String requestBody = """
                {
                  "text": "A valid local text fixture for language validation.",
                  "questionsPerType": {"MCQ_SINGLE": 1},
                  "difficulty": "MEDIUM",
                  "language": "%s"
                }
                """.formatted(invalidLanguage);

        String responseBody = mockMvc.perform(post("/api/v1/quizzes/generate-from-text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody)
                        .with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value(GenerationLanguagePolicy.INVALID_LANGUAGE_MESSAGE))
                .andReturn().getResponse().getContentAsString();

        assertThat(responseBody).doesNotContain(invalidLanguage);
        verifyNoInteractions(documentValidationService, rateLimitService, quizService);
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    @DisplayName("Rejects unsafe upload language before reading or validating the file")
    void rejectsUnsafeUploadLanguageBeforeFileProcessing() throws Exception {
        String privateCanary = "PRIVATE_LANGUAGE_CANARY";
        String invalidLanguage = "English\n" + privateCanary;

        String responseBody = mockMvc.perform(uploadRequest().param("language", invalidLanguage))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value(GenerationLanguagePolicy.INVALID_LANGUAGE_MESSAGE))
                .andReturn().getResponse().getContentAsString();

        assertThat(responseBody).doesNotContain(privateCanary);
        verifyNoInteractions(documentValidationService, rateLimitService, quizService);
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void invalidUploadCountNamesTheFieldWithoutQuotingTheChapter() throws Exception {
        var response = mockMvc.perform(uploadRequest("{\"MCQ_SINGLE\":\"PRIVATE_CHAPTER\"}", "MEDIUM"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("questionsPerType")))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE_CHAPTER", "Jackson", "java.lang");
        verifyNoInteractions(rateLimitService, quizService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "document"})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void invalidJsonMetadataNeverEchoesParserInput(String source) throws Exception {
        String input = source.equals("text") ? "\"text\":\"PRIVATE_SOURCE\"" :
                "\"documentId\":\"" + UUID.randomUUID() + "\"";
        var response = mockMvc.perform(post("/api/v1/quizzes/generate-from-" + source)
                        .contentType(MediaType.APPLICATION_JSON).with(csrf())
                        .content("{" + input + ",\"questionsPerType\":{\"MCQ_SINGLE\":1},"
                                + "\"difficulty\":\"PRIVATE_DIFFICULTY\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE_", "java.lang", "uk.gegc");
        verifyNoInteractions(rateLimitService, quizService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "{\"TRUE_FALSE\":0}", "{\"TRUE_FALSE\":11}", "{\"PRIVATE_KEY\":1}"})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void invalidUploadCountsCannotReachGeneration(String counts) throws Exception {
        var response = mockMvc.perform(uploadRequest(counts, "EASY"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE_", "java.lang", "uk.gegc");
        verifyNoInteractions(rateLimitService, quizService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"difficulty", "quizScope", "chunkingStrategy", "maxChunkSize"})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void invalidUploadOptionNamesOnlyTheParameter(String field) throws Exception {
        var request = field.equals("difficulty") ? uploadRequest("{\"TRUE_FALSE\":1}", "PRIVATE_OPTION")
                : uploadRequest().param(field, "PRIVATE_OPTION");
        var response = mockMvc.perform(request).andExpect(status().isBadRequest())
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).contains(field).doesNotContain("PRIVATE_OPTION");
        verifyNoInteractions(rateLimitService, quizService);
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void validationAndMvcRenderingDoNotRepeatPrivateTextEvenAtDebug() throws Exception {
        String title = "PRIVATE_TITLE".repeat(10);
        try (var logs = new GenerationLogCapture("org.springframework.web.servlet.mvc.method.annotation.RequestResponseBodyMethodProcessor",
                "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver")) {
            var response = mockMvc.perform(post("/api/v1/quizzes/generate-from-text").with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"text":"PRIVATE_SOURCE","quizTitle":"%s","questionsPerType":{"TRUE_FALSE":1}}
                                    """.formatted(title)))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("quizTitle"))
                    .andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain("PRIVATE_");
            verifyNoInteractions(rateLimitService, quizService);
            stubGenerationResponse();
            mockMvc.perform(uploadRequest()).andExpect(status().isAccepted());
            logs.assertNoPrivateData();
        }
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void nestedFailuresAreNotRenderedOrLoggedAndTheNextRequestCanStillRun() throws Exception {
        var sql = new java.sql.SQLException("PRIVATE_BIND");
        sql.setNextException(new java.sql.SQLException("PRIVATE_CHAIN"));
        var failure = new RuntimeException("PRIVATE_SOURCE", sql);
        failure.addSuppressed(new IllegalStateException("PRIVATE_ROLLBACK"));
        when(quizService.generateQuizFromUpload(eq(USERNAME), any(), any(), isNull()))
                .thenThrow(failure).thenReturn(generationResponse());
        try (var logs = new GenerationLogCapture("uk.gegc.quizmaker.shared.api.advice.GlobalExceptionHandler",
                "org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver")) {
            var body = mockMvc.perform(uploadRequest()).andExpect(status().isInternalServerError())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).contains("An unexpected error occurred").doesNotContain("PRIVATE_");
            mockMvc.perform(uploadRequest()).andExpect(status().isAccepted());
            logs.assertNoPrivateData();
        }
    }

    @ParameterizedTest
    @CsvSource({"text,true", "document,true", "upload,true", "text,false", "document,false", "upload,false"})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void rejectsASecondJsonValueBeforeDispatch(String source, boolean complete) throws Exception {
        String suffix = complete ? " {\"text\":\"PRIVATE_SECOND\"}" : " {\"text\":\"PRIVATE_PARTIAL";
        String counts = "{\"MCQ_SINGLE\":2}";
        var request = source.equals("upload") ? uploadRequest(counts + suffix, "MEDIUM")
                : jsonRequest(source, counts, "\"difficulty\":\"MEDIUM\"", suffix);

        var response = mockMvc.perform(request.header("Idempotency-Key", "original-command"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE_", "Jackson", "JsonToken", "java.lang");
        verifyNoInteractions(documentValidationService, documentProcessingService, rateLimitService, quizService);
    }

    @ParameterizedTest
    @CsvSource({"text,10.5", "document,10.5", "upload,10.5",
            "text,11", "document,11", "upload,11",
            "text,1.25", "document,1.25", "upload,1.25"})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void rejectsInvalidCountsBeforeClaimingTheCommand(String source, String count) throws Exception {
        String counts = "{\"MCQ_SINGLE\":" + count + "}";
        var request = source.equals("upload") ? uploadRequest(counts, "MEDIUM")
                : jsonRequest(source, counts, "\"difficulty\":\"MEDIUM\"");
        var response = mockMvc.perform(request.header("Idempotency-Key", "original-command"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE_", "java.lang", "Jackson");
        verifyNoInteractions(rateLimitService, quizService, documentProcessingService);
    }

    @ParameterizedTest
    @CsvSource({"text,difficulty,1", "document,difficulty,1", "text,chunkingStrategy,0",
            "text,quizScope,0", "document,quizScope,0", "text,maxChunkSize,1000.5",
            "text,estimatedTimePerQuestion,1.5", "document,estimatedTimePerQuestion,1.5",
            "document,chapterNumber,2.5", "text,chunkIndices,[0.3]"})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void rejectsEnumOrdinalsAndFractionalIntegerSettings(String source, String field, String value) throws Exception {
        var response = mockMvc.perform(jsonRequest(source, "{\"MCQ_SINGLE\":1}", "\"" + field + "\":" + value))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE_", "java.lang", "uk.gegc");
        verifyNoInteractions(rateLimitService, quizService, documentProcessingService);
    }

    @Test
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void uploadRequiresTheDifficultyNameEvenForAValidOrdinal() throws Exception {
        mockMvc.perform(uploadRequest("{\"MCQ_SINGLE\":10}", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("difficulty")));
        verifyNoInteractions(documentValidationService, rateLimitService, quizService);
    }

    @ParameterizedTest
    @CsvSource({"quizTitle,101", "quizDescription,501", "estimatedTimePerQuestion,0",
            "estimatedTimePerQuestion,11"})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void validatesTheAssembledUploadBeforeStartingGeneration(String field, int limit) throws Exception {
        String value = field.equals("estimatedTimePerQuestion") ? Integer.toString(limit)
                : "PRIVATE_" + "x".repeat(limit - "PRIVATE_".length());
        var response = mockMvc.perform(uploadRequest().param(field, value))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.violations[0].field").value(field))
                .andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain("PRIVATE_");
        verifyNoInteractions(documentValidationService, rateLimitService, quizService, documentProcessingService);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 10})
    @WithMockUser(username = USERNAME, roles = "ADMIN")
    void acceptsBoundaryValuesWithoutChangingTheRequestedAmount(int count) throws Exception {
        String counts = "{\"MCQ_SINGLE\":" + count + "}";
        String settings = "\"difficulty\":\"MEDIUM\",\"estimatedTimePerQuestion\":" + count;
        var response = generationResponse();
        when(quizService.startQuizGeneration(eq(USERNAME), any(), isNull())).thenReturn(response);
        when(quizService.generateQuizFromText(eq(USERNAME), any(), isNull())).thenReturn(response);
        stubGenerationResponse();
        mockMvc.perform(jsonRequest("text", counts, settings)).andExpect(status().isAccepted());
        mockMvc.perform(jsonRequest("document", counts, settings)).andExpect(status().isAccepted());
        mockMvc.perform(uploadRequest(counts, "MEDIUM").param("quizTitle", "t".repeat(100))
                        .param("quizDescription", "d".repeat(500)).param("estimatedTimePerQuestion", Integer.toString(count)))
                .andExpect(status().isAccepted());

        var text = ArgumentCaptor.forClass(GenerateQuizFromTextRequest.class);
        var document = ArgumentCaptor.forClass(GenerateQuizFromDocumentRequest.class);
        var upload = ArgumentCaptor.forClass(GenerateQuizFromUploadRequest.class);
        verify(quizService).generateQuizFromText(eq(USERNAME), text.capture(), isNull());
        verify(quizService).startQuizGeneration(eq(USERNAME), document.capture(), isNull());
        verify(quizService).generateQuizFromUpload(eq(USERNAME), any(), upload.capture(), isNull());
        assertThat(text.getValue().questionsPerType().values()).containsExactly(count);
        assertThat(document.getValue().questionsPerType().values()).containsExactly(count);
        assertThat(upload.getValue().questionsPerType().values()).containsExactly(count);
        assertThat(upload.getValue().estimatedTimePerQuestion()).isEqualTo(count);
        assertThat(upload.getValue().quizTitle()).hasSize(100);
        assertThat(upload.getValue().quizDescription()).hasSize(500);
    }

    private MockHttpServletRequestBuilder jsonRequest(String source, String counts, String settings) {
        return jsonRequest(source, counts, settings, "");
    }

    private MockHttpServletRequestBuilder jsonRequest(String source, String counts, String settings, String suffix) {
        String input = source.equals("text") ? "\"text\":\"PRIVATE_SOURCE\"" :
                "\"documentId\":\"" + UUID.randomUUID() + "\"";
        return post("/api/v1/quizzes/generate-from-" + source).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{" + input + ",\"questionsPerType\":" + counts + "," + settings + "}" + suffix);
    }

    private MockHttpServletRequestBuilder uploadRequest() {
        return uploadRequest("{\"MCQ_SINGLE\":1}", "MEDIUM");
    }

    private MockHttpServletRequestBuilder uploadRequest(String counts, String difficulty) {
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "notes.txt",
                MediaType.TEXT_PLAIN_VALUE,
                "A valid local text fixture for upload validation.".getBytes(StandardCharsets.UTF_8)
        );
        return MockMvcRequestBuilders.multipart("/api/v1/quizzes/generate-from-upload")
                .file(file)
                .param("questionsPerType", counts)
                .param("difficulty", difficulty)
                .with(csrf());
    }

    private void stubGenerationResponse() {
        when(quizService.generateQuizFromUpload(
                anyString(),
                any(MultipartFile.class),
                any(GenerateQuizFromUploadRequest.class),
                isNull()
        )).thenReturn(generationResponse());
    }

    private QuizGenerationResponse generationResponse() {
        return new QuizGenerationResponse(
                UUID.randomUUID(),
                GenerationStatus.PROCESSING,
                "Quiz generation started successfully",
                30L
        );
    }
}
