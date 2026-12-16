package uk.gegc.quizmaker.features.recording.api;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.tomcat.util.http.fileupload.impl.IOFileUploadException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.conversion.config.RecordingLimitsProperties;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService;
import uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Rejected;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import static uk.gegc.quizmaker.features.recording.application.RecordingAdmissionService.Failure.UNAVAILABLE;

class RecordingUploadControllerTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void temporaryFileFailuresDuringParsingRemainUnavailable(boolean wrapped) throws Exception {
        var admissions = mock(RecordingAdmissionService.class);
        var controller = new RecordingUploadController(admissions, new RecordingMimeProperties(null),
                new RecordingLimitsProperties(null, null, null));
        var request = mock(HttpServletRequest.class);
        when(request.getContentType()).thenReturn("multipart/form-data; boundary=recording");
        var failure = new IOException("private temporary path");
        when(request.getParts()).thenThrow(wrapped ? new IOFileUploadException("write failed", failure) : failure);

        var rejected = assertThrows(Rejected.class, () -> controller.upload(request));
        assertThat(rejected.reason()).isEqualTo(UNAVAILABLE);
        assertThat(rejected).hasNoCause().hasMessageNotContaining("private");
        verifyNoInteractions(admissions);
    }
}
