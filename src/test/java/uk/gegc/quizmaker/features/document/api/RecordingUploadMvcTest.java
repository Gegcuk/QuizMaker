package uk.gegc.quizmaker.features.document.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gegc.quizmaker.BaseIntegrationTest;
import uk.gegc.quizmaker.features.ai.application.AiQuizGenerationService;
import uk.gegc.quizmaker.features.billing.application.InternalBillingService;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingCaps.AudioDuration;
import uk.gegc.quizmaker.features.conversion.application.RecordingConverter;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.document.application.DocumentValidationService;
import uk.gegc.quizmaker.features.user.domain.model.RoleName;
import uk.gegc.quizmaker.features.user.domain.model.User;
import uk.gegc.quizmaker.features.user.domain.repository.RoleRepository;
import uk.gegc.quizmaker.features.user.domain.repository.UserRepository;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Real security, upload services and staging. Keep all recording processing internal. */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Sql(scripts = {"/db/migration/V21__add_active_job_constraint.sql", "/db/migration/V204__create_quiz_generation_start_windows.sql"},
        executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
@Sql(statements = "DROP TABLE IF EXISTS quiz_generation_start_windows",
        executionPhase = Sql.ExecutionPhase.AFTER_TEST_CLASS)
class RecordingUploadMvcTest extends BaseIntegrationTest {
    private static final String DOCUMENT = "/api/documents/upload";
    private static final String NORMALIZED = "/api/v1/documentProcess/documents";
    private static final String GENERATE = "/api/v1/quizzes/generate-from-upload";
    private static final List<String> ROUTES = List.of(DOCUMENT, NORMALIZED, GENERATE);

    @TempDir static Path storage;

    @DynamicPropertySource
    static void storageRoot(DynamicPropertyRegistry properties) {
        properties.add("quizmaker.document.processing.storage-root", () -> storage.toString());
    }

    @Autowired DocumentValidationService validation;
    @Autowired UserRepository users;
    @Autowired RoleRepository roles;
    @Autowired Clock clock;
    @MockitoBean RecordingConverter converter;
    @MockitoBean MediaTranscriptionService transcription;
    @MockitoBean InternalBillingService billing;
    @MockitoBean AiQuizGenerationService generation;

    @Test
    void onlyTheExplicitInternalCheckAcceptsARecording() throws Exception {
        String author = author(true);
        var recording = wave();
        var before = counts();
        var deadline = clock.instant().plusSeconds(60);

        assertThat(validation.validateRecordingUpload(recording, 0, deadline))
                .isEqualTo(new RecordingInspector.Verified(Format.WAV, "audio/wav", 0,
                        recording.getSize(), new AudioDuration(8_000, 8_000)));
        assertThat(validation.validateRecordingUpload(
                new MockMultipartFile("file", "private.wav", "audio/wav", "%PDF-1.7".getBytes(US_ASCII)),
                0, deadline)).isEqualTo(RecordingInspector.Failure.INVALID_SOURCE);
        assertThat(validation.isSupportedFileType("audio/wav")).isFalse();
        verifyNoInteractions(converter, transcription, billing, generation);
        assertThat(counts()).isEqualTo(before);

        for (String route : ROUTES) {
            var response = mockMvc.perform(upload(route, recording).with(user(author)))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(jsonPath("$.type").value("https://quizzence.com/docs/errors/document-type-mismatch"))
                    .andExpect(jsonPath("$.status").value(415))
                    .andReturn().getResponse();
            assertThat(response.getContentAsString()).doesNotContain("private.wav", "RIFF", storage.toString());
            assertThat(storage.resolve(".staging")).isEmptyDirectory();
            assertThat(counts()).isEqualTo(before);
        }
        verifyNoInteractions(converter, transcription, billing, generation);
    }

    @Test
    void stillPublishesTextThroughBothDocumentRoutes() throws Exception {
        String author = author(true);
        var before = counts();
        var notes = new MockMultipartFile("file", "lecture.txt", "text/plain",
                "Tectonic plates move slowly over the mantle.".getBytes(US_ASCII));

        mockMvc.perform(upload(DOCUMENT, notes).with(user(author)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.originalFilename").value("lecture.txt"));
        mockMvc.perform(upload(NORMALIZED, notes).with(user(author)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("NORMALIZED"));

        assertThat(counts()).containsExactly(before.get(0) + 1, before.get(1) + 1, before.get(2));
        assertThat(storage.resolve(".staging")).isEmptyDirectory();
        verifyNoInteractions(converter, transcription, billing, generation);
    }

    @Test
    void stillRequiresAuthenticationAndQuizCreationPermission() throws Exception {
        var before = counts();
        for (String route : ROUTES) {
            mockMvc.perform(upload(route, wave())).andExpect(status().isUnauthorized());
        }
        mockMvc.perform(upload(GENERATE, wave()).with(user(author(false)))).andExpect(status().isForbidden());
        assertThat(counts()).isEqualTo(before);
        verifyNoInteractions(converter, transcription, billing, generation);
    }

    private MockMultipartHttpServletRequestBuilder upload(String route, MockMultipartFile file) {
        var request = multipart(route).file(file);
        if (GENERATE.equals(route)) {
            request.param("questionsPerType", "{\"MCQ_SINGLE\":1}").param("difficulty", "MEDIUM");
        }
        return request;
    }

    private List<Long> counts() {
        return List.of(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM documents", Long.class),
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM normalized_documents", Long.class),
                jdbcTemplate.queryForObject("SELECT COUNT(*) FROM quiz_generation_jobs", Long.class));
    }

    private String author(boolean creator) {
        var account = new User();
        account.setUsername("lecture_" + UUID.randomUUID().toString().substring(0, 8));
        account.setEmail(account.getUsername() + "@example.com");
        account.setHashedPassword(UUID.randomUUID().toString());
        account.setActive(true);
        if (creator) {
            account.setRoles(Set.of(roles.findByRoleName(RoleName.ROLE_ADMIN.name()).orElseThrow()));
        }
        return users.saveAndFlush(account).getUsername();
    }

    private MockMultipartFile wave() {
        var bytes = ByteBuffer.allocate(44 + 8_000).order(ByteOrder.LITTLE_ENDIAN);
        bytes.put("RIFF".getBytes(US_ASCII)).putInt(36 + 8_000).put("WAVEfmt ".getBytes(US_ASCII));
        bytes.putInt(16).putShort((short) 1).putShort((short) 1).putInt(8_000).putInt(8_000);
        bytes.putShort((short) 1).putShort((short) 8).put("data".getBytes(US_ASCII)).putInt(8_000);
        return new MockMultipartFile("file", "private.wav", "audio/wav", bytes.array());
    }
}
