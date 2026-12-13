package uk.gegc.quizmaker.features.document.application;

import org.springframework.web.multipart.MultipartFile;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.document.api.dto.ProcessDocumentRequest;

import java.time.Instant;

public interface DocumentValidationService {

    /**
     * Validate file upload parameters
     */
    void validateFileUpload(MultipartFile file, String chunkingStrategy, Integer maxChunkSize);

    /**
     * Inspect an authorized multipart recording outside a transaction. The caller supplies the
     * zero-based audio track and absolute local deadline. This neither admits a document nor
     * creates a transcription stage. A successful result applies only to the inspected input.
     */
    RecordingInspector.Result validateRecordingUpload(MultipartFile file, int audioStream, Instant deadline);

    /**
     * Validate reprocess document request
     */
    void validateReprocessRequest(ProcessDocumentRequest request);

    /**
     * Check if file type is supported
     */
    boolean isSupportedFileType(String contentType);
}
