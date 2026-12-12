package uk.gegc.quizmaker.features.conversion.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.web.MockMultipartFile;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.TranscriptionTransport;
import uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingLimits;
import uk.gegc.quizmaker.features.document.application.StagedDocumentUpload;
import uk.gegc.quizmaker.features.document.application.impl.LocalDocumentUploadStagingService;
import uk.gegc.quizmaker.features.media.config.MediaStorageProperties;
import uk.gegc.quizmaker.shared.exception.DocumentTypeMismatchException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.util.Throwables.getStackTrace;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class RecordingMimePropertiesTest {
    private static final String PROPERTY = "quizmaker.ingestion.recording.mime.allowed-types";
    private static final String ENV_PREFIX = "QUIZMAKER_INGESTION_RECORDING_MIME_";
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(RecordingMimeConfiguration.class);

    @Test
    void defaultsCoverTheFiveRecordingFormatsWithoutGrantingCrossFormatMatches() {
        runner.run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(RecordingMimeProperties.class);
            RecordingMimeProperties types = context.getBean(RecordingMimeProperties.class);
            assertThat(types.allowedTypes()).containsExactlyInAnyOrder(
                    "audio/mpeg", "audio/mp4", "audio/wav", "video/mp4", "audio/webm", "video/webm");
            assertThat(types.allows(Format.MP3, "audio/mpeg")).isTrue();
            assertThat(types.allows(Format.M4A, "audio/mp4")).isTrue();
            assertThat(types.allows(Format.WAV, "audio/wav")).isTrue();
            assertThat(types.allows(Format.MP4, "audio/mp4")).isTrue();
            assertThat(types.allows(Format.MP4, "video/mp4")).isTrue();
            assertThat(types.allows(Format.WEBM, "audio/webm")).isTrue();
            assertThat(types.allows(Format.WEBM, "video/webm")).isTrue();
            assertThat(types.allows(Format.M4A, "video/mp4")).isFalse();
            assertThat(types.allows(Format.WAV, "audio/mpeg")).isFalse();
            assertThat(types.allows(Format.MP4, "video/*")).isFalse();
            assertThat(types.allows(Format.MP4, "video/mp4;codecs=avc1")).isFalse();
            assertThat(types.allows(null, "audio/mp4")).isFalse();
            assertThat(types.allows(Format.MP4, null)).isFalse();
            assertThatThrownBy(() -> types.allowedTypes().clear()).isInstanceOf(UnsupportedOperationException.class);
        });
    }

    @Test
    void explicitTypesReplaceDefaultsAndCannotStartPreparationOrTranscription() {
        PreparedAudioSource audio = mock(PreparedAudioSource.class);
        MediaTranscriptionService service = mock(MediaTranscriptionService.class);
        TranscriptionTransport transport = mock(TranscriptionTransport.class);
        runner.withBean(PreparedAudioSource.class, () -> audio)
                .withBean(MediaTranscriptionService.class, () -> service)
                .withBean(TranscriptionTransport.class, () -> transport)
                .withPropertyValues(PROPERTY + "=VIDEO/MP4, audio/mpeg,video/mp4")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RecordingMimeProperties types = context.getBean(RecordingMimeProperties.class);
                    assertThat(types.allowedTypes()).containsExactlyInAnyOrder("video/mp4", "audio/mpeg");
                    assertThat(types.allows(Format.MP4, "Video/MP4")).isTrue();
                    assertThat(types.allows(Format.MP4, "audio/mp4")).isFalse();
                    assertThat(types.allows(Format.WAV, "audio/wav")).isFalse();
                    assertThatThrownBy(() -> types.allowedTypes().add("audio/wav"))
                            .isInstanceOf(UnsupportedOperationException.class);
                });
        verifyNoInteractions(audio, service, transport);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "audio/mpeg,,audio/wav", "audio/mpeg,", "video/*", "audio/*", "*/*",
            "audio", "video/mp4;codecs=avc1", "audio/mpeg,video/ogg", "application/pdf",
            "audio /wav", "application/octet-stream", "audio/mpeg,video/mp4,*/*"})
    void invalidConfigurationPreventsStartupEvenAlongsideValidTypes(String value) {
        runner.withPropertyValues(PROPERTY + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasStackTraceContaining(PROPERTY);
        });
    }

    @Test
    void misspelledAllowlistCannotSilentlyRestoreAllDefaults() {
        runner.withPropertyValues("quizmaker.ingestion.recording.mime.allowed-typs=audio/wav")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining("allowed-typs");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"ALLOWEDTYPES", "ALLOWEDTYPES_", "ALLOWED_TYPES",
            "ALLOWEDTYPES_0", "ALLOWED_TYPES_0", "ALLOWEDTYPES_0_"})
    void environmentOverrideRestrictsTheListToWav(String suffix) {
        withEnvironment(Map.of(ENV_PREFIX + suffix, "audio/wav",
                        "QUIZMAKER_INGESTION_RECORDING_OTHER", "unrelated"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RecordingMimeProperties types = context.getBean(RecordingMimeProperties.class);
                    assertThat(types.allowedTypes()).containsExactly("audio/wav");
                    assertThat(types.allows(Format.WAV, "audio/wav")).isTrue();
                    assertThat(types.allows(Format.MP4, "video/mp4")).isFalse();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"ALLOWEDTYPS", "ALLOWED_TYPS", "ALLOWEDTYPES_EXTRA",
            "ALLOWED_TYPES_", "ALLOWED_TYPES_0_", "ALLOWED_TYPES_1"})
    void unknownRecordingEnvironmentKeyCannotRestoreDefaults(String suffix) {
        withEnvironment(Map.of(ENV_PREFIX + suffix, "audio/wav"))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining(ENV_PREFIX + "ALLOWEDTYPES");
                });
    }

    @ParameterizedTest
    @CsvSource({
            "ALLOWEDTYPES_0, ALLOWEDTYPES_1",
            "ALLOWEDTYPES_0, ALLOWED_TYPES_1",
            "ALLOWED_TYPES_0, ALLOWEDTYPES_1_"
    })
    void consecutiveEnvironmentEntriesPreserveBothRestrictions(String first, String second) {
        withEnvironment(Map.of(ENV_PREFIX + first, "audio/wav", ENV_PREFIX + second, "audio/mpeg"))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(RecordingMimeProperties.class).allowedTypes())
                            .containsExactlyInAnyOrder("audio/wav", "audio/mpeg");
                });
    }

    @ParameterizedTest
    @CsvSource({
            "ALLOWEDTYPES, ALLOWED_TYPES, audio/wav",
            "ALLOWEDTYPES, ALLOWEDTYPES_, video/mp4",
            "ALLOWED_TYPES, ALLOWEDTYPES_, audio/wav",
            "ALLOWEDTYPES, ALLOWEDTYPES_0, audio/wav",
            "ALLOWEDTYPES, ALLOWEDTYPES_0, video/*",
            "ALLOWED_TYPES, ALLOWEDTYPES_0_, video/mp4",
            "ALLOWEDTYPES_, ALLOWED_TYPES_0, audio/wav",
            "ALLOWEDTYPES_0, ALLOWED_TYPES_0, audio/wav",
            "ALLOWEDTYPES_0, ALLOWEDTYPES_0_, audio/wav",
            "ALLOWED_TYPES_0, ALLOWEDTYPES_0_, video/mp4"
    })
    void ambiguousEnvironmentNamesFailEvenWhenValuesAgree(String first, String second, String otherValue) {
        assertEnvironmentConflict(Map.of(ENV_PREFIX + first, "video/mp4", ENV_PREFIX + second, otherValue));
    }

    @Test
    void aValidFirstIndexCannotHideDuplicateNamesForALaterIndex() {
        assertEnvironmentConflict(Map.of(ENV_PREFIX + "ALLOWEDTYPES_0", "audio/mpeg",
                ENV_PREFIX + "ALLOWED_TYPES_1", "audio/wav", ENV_PREFIX + "ALLOWEDTYPES_1_", "video/mp4"));
    }

    private void assertEnvironmentConflict(Map<String, Object> variables) {
        withEnvironment(variables).run(context -> {
            assertThat(context).hasFailed();
            assertThat(getStackTrace(context.getStartupFailure()))
                    .contains("Conflicting recording MIME environment keys", ENV_PREFIX + "ALLOWEDTYPES")
                    .doesNotContain("video/mp4", "audio/wav", "video/*", "audio/mpeg");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"ALLOWEDTYPS", "ALLOWED_TYPES_2"})
    void aValidEntryDoesNotHideAnUnknownKeyOrSkippedIndex(String suffix) {
        withEnvironment(Map.of(ENV_PREFIX + "ALLOWED_TYPES_0", "audio/wav",
                        ENV_PREFIX + suffix, "synthetic-value-to-redact"))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(getStackTrace(context.getStartupFailure()))
                            .contains(ENV_PREFIX + "ALLOWEDTYPES")
                            .doesNotContain("synthetic-value-to-redact");
                });
    }

    @Test
    void correctEnvironmentKeyStillValidatesItsValue() {
        withEnvironment(Map.of(ENV_PREFIX + "ALLOWEDTYPES", "video/*"))
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).hasStackTraceContaining(PROPERTY);
                });
    }

    private ApplicationContextRunner withEnvironment(Map<String, Object> variables) {
        return runner.withInitializer(context -> {
            String name = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
            context.getEnvironment().getPropertySources()
                    .replace(name, new SystemEnvironmentPropertySource(name, variables));
        });
    }

    @Test
    void bindingKeepsExistingDocumentAndAssetRulesSeparate(@TempDir Path root) {
        runner.withUserConfiguration(MediaStorageProperties.class, DocumentProcessingLimits.class,
                        LocalDocumentUploadStagingService.class)
                .withBean(DocumentIngestionMetrics.class, () -> mock(DocumentIngestionMetrics.class))
                .withPropertyValues(PROPERTY + "[0]=video/mp4", PROPERTY + "[1]=audio/wav",
                        "app.media.limits.allowed-document-mime-types=application/pdf",
                        "app.media.limits.allowed-image-mime-types=image/png,image/webp",
                        "quizmaker.document.processing.storage-root=" + root)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RecordingMimeProperties types = context.getBean(RecordingMimeProperties.class);
                    assertThat(types.allowedTypes()).containsExactlyInAnyOrder("video/mp4", "audio/wav");
                    MediaStorageProperties.Limits assets = context.getBean(MediaStorageProperties.class).getLimits();
                    assertThat(assets.getAllowedDocumentMimeTypes()).containsExactly("application/pdf");
                    assertThat(assets.getAllowedImageMimeTypes()).containsExactly("image/png", "image/webp");

                    LocalDocumentUploadStagingService staging = context.getBean(LocalDocumentUploadStagingService.class);
                    assertStaged(staging, "notes.txt", "text/plain", "Lesson notes".getBytes(UTF_8));
                    assertStaged(staging, "notes.pdf", "application/pdf", "%PDF-1.7\n".getBytes(UTF_8));
                    assertStaged(staging, "notes.epub", "application/epub+zip", epubHeader());
                    MockMultipartFile lecture = new MockMultipartFile("file", "lecture.mp4", "video/mp4",
                            new byte[]{0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 0, 0, 0, 0});
                    assertThat(types.allows(Format.MP4, lecture.getContentType())).isTrue();
                    assertThatThrownBy(() -> staging.stage(lecture)).isInstanceOf(DocumentTypeMismatchException.class);
                    assertThat(root.resolve(".staging")).isEmptyDirectory();
                });
    }

    private static void assertStaged(LocalDocumentUploadStagingService staging, String name, String type, byte[] data) {
        StagedDocumentUpload upload = staging.stage(new MockMultipartFile("file", name, type, data));
        try {
            assertThat(upload.detectedContentType()).isEqualTo(type);
        } finally {
            staging.discard(upload.stagingPath());
        }
    }

    private static byte[] epubHeader() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("mimetype"));
            zip.write("application/epub+zip".getBytes(UTF_8));
        }
        return bytes.toByteArray();
    }
}
