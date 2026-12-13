package uk.gegc.quizmaker.features.document.application.impl;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Failure;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingLimits;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("Document upload validation compatibility")
class DocumentValidationServiceImplTest {

    private static final Instant DEADLINE = Instant.parse("2026-12-13T12:00:00Z");
    private final DocumentIngestionMetrics metrics = mock(DocumentIngestionMetrics.class);
    private final RecordingInspector inspector = mock(RecordingInspector.class);
    private final DocumentValidationServiceImpl validationService =
            new DocumentValidationServiceImpl(
                    DocumentProcessingLimits.defaults(),
                    metrics, new RecordingMimeProperties(null), inspector);

    @Test
    void rejectsUnsupportedDeclaredPairsBeforeOpeningTheStream() throws IOException {
        for (String[] pair : new String[][]{
                {null, "audio/wav"}, {"upload", "audio/wav"}, {"a.wav.pdf", "audio/wav"},
                {"a\0.wav", "audio/wav"}, {"a.avi", "video/avi"}, {"a.wav", null},
                {"a.wav", ""}, {"a.wav", "application/octet-stream"}, {"a.wav", "audio/*"},
                {"a.wav", "audio/wav; charset=utf-8"}, {"a.mp3", "audio/wav"}, {"a.m4a", "video/mp4"}
        }) {
            var file = mock(MultipartFile.class);
            when(file.getOriginalFilename()).thenReturn(pair[0]);
            when(file.getContentType()).thenReturn(pair[1]);
            assertThat(validationService.validateRecordingUpload(file, 0, DEADLINE))
                    .isEqualTo(Failure.UNSUPPORTED_TYPE);
            verify(file, never()).getInputStream();
        }
        verifyNoInteractions(inspector);
    }

    @Test
    void requiresAnUploadAndServerSelectedContextOutsideTransactions() {
        assertThat(validationService.validateRecordingUpload(null, 0, DEADLINE)).isEqualTo(Failure.INVALID_UPLOAD);
        var empty = new MockMultipartFile("file", "lecture.wav", "audio/wav", new byte[0]);
        assertThat(validationService.validateRecordingUpload(empty, 0, DEADLINE)).isEqualTo(Failure.INVALID_UPLOAD);
        var file = mock(MultipartFile.class);
        assertThat(validationService.validateRecordingUpload(file, -1, DEADLINE)).isEqualTo(Failure.INVALID_CONTEXT);
        assertThat(validationService.validateRecordingUpload(file, 0, null)).isEqualTo(Failure.INVALID_CONTEXT);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThat(validationService.validateRecordingUpload(file, 0, DEADLINE)).isEqualTo(Failure.INVALID_CONTEXT);
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(file, inspector);
    }

    @Test
    void respectsRestrictedConfigurationBeforeReading() throws IOException {
        var restricted = new DocumentValidationServiceImpl(DocumentProcessingLimits.defaults(), metrics,
                new RecordingMimeProperties(Set.of("audio/wav")), inspector);
        var file = mock(MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn("lecture.mp4");
        when(file.getContentType()).thenReturn("video/mp4");
        assertThat(restricted.validateRecordingUpload(file, 0, DEADLINE)).isEqualTo(Failure.UNSUPPORTED_TYPE);
        verify(file, never()).getInputStream();
        verifyNoInteractions(inspector);
    }

    @Test
    void preservesTheSelectedTrackAndDeadlineAndClosesOnInspectorFailure() throws IOException {
        var file = mock(MultipartFile.class);
        var stream = mock(InputStream.class);
        when(file.getOriginalFilename()).thenReturn("lecture.MP4");
        when(file.getContentType()).thenReturn(" VIDEO/MP4 ");
        when(file.getInputStream()).thenReturn(stream);
        var request = new RecordingInspector.Request(Format.MP4, "video/mp4", 1, DEADLINE);
        when(inspector.inspect(request, stream)).thenThrow(new IllegalStateException("private source metadata"));
        assertThat(validationService.validateRecordingUpload(file, 1, DEADLINE)).isEqualTo(Failure.UNAVAILABLE);
        verify(inspector).inspect(request, stream);
        verify(stream).close();
        verify(file, never()).getBytes();
    }

    @Test
    void doesNotInspectWhenTheUploadCannotBeOpened() throws IOException {
        var file = mock(MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn("private.wav");
        when(file.getContentType()).thenReturn("audio/wav");
        when(file.getInputStream()).thenThrow(new IOException("private path"));
        assertThat(validationService.validateRecordingUpload(file, 0, DEADLINE)).isEqualTo(Failure.UNAVAILABLE);
        verifyNoInteractions(inspector);
    }

    @Test
    @DisplayName("Preserves the legacy 100-character minimum for document-only uploads")
    void documentOnlyUploadStillAcceptsLegacyMinimum() {
        assertThatCode(() -> validationService.validateFileUpload(validFile(), null, 100))
                .doesNotThrowAnyException();
        verify(metrics).recordEvent(
                DocumentIngestionMetrics.Stage.VALIDATION,
                DocumentIngestionMetrics.Outcome.ACCEPTED,
                DocumentIngestionMetrics.Reason.NONE);
    }

    @Test
    @DisplayName("Continues rejecting document-only uploads below the legacy minimum")
    void documentOnlyUploadRejectsBelowLegacyMinimum() {
        assertThatThrownBy(() -> validationService.validateFileUpload(validFile(), null, 99))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("between 100 and 100000");
        verify(metrics).recordEvent(
                DocumentIngestionMetrics.Stage.VALIDATION,
                DocumentIngestionMetrics.Outcome.REJECTED,
                DocumentIngestionMetrics.Reason.INVALID_INPUT);
    }

    private MockMultipartFile validFile() {
        return new MockMultipartFile("file", "notes.txt", "text/plain", new byte[]{0x41});
    }
}
