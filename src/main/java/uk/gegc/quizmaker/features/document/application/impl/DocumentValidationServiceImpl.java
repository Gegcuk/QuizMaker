package uk.gegc.quizmaker.features.document.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector;
import uk.gegc.quizmaker.features.conversion.application.RecordingInspector.Failure;
import uk.gegc.quizmaker.features.conversion.config.RecordingMimeProperties;
import uk.gegc.quizmaker.features.document.api.dto.ProcessDocumentRequest;
import uk.gegc.quizmaker.features.document.application.DocumentIngestionMetrics;
import uk.gegc.quizmaker.features.document.application.DocumentProcessingLimits;
import uk.gegc.quizmaker.features.document.application.DocumentValidationService;
import uk.gegc.quizmaker.shared.exception.DocumentUploadLimitExceededException;

import java.io.IOException;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class DocumentValidationServiceImpl implements DocumentValidationService {

    private static final int MIN_CHUNK_SIZE = 100;
    private static final int MAX_CHUNK_SIZE = 100000;

    private final DocumentProcessingLimits limits;
    private final DocumentIngestionMetrics metrics;
    private final RecordingMimeProperties recordingMime;
    private final RecordingInspector recordingInspector;

    @Override
    public RecordingInspector.Result validateRecordingUpload(MultipartFile file, int audioStream, Instant deadline) {
        var result = inspectRecording(file, audioStream, deadline);
        if (result instanceof Failure failure) {
            var reason = switch (failure) {
                case INVALID_UPLOAD -> DocumentIngestionMetrics.Reason.INVALID_INPUT;
                case BYTE_LIMIT_EXCEEDED -> DocumentIngestionMetrics.Reason.UPLOAD_SIZE;
                case DURATION_LIMIT_EXCEEDED -> DocumentIngestionMetrics.Reason.RESOURCE_LIMIT;
                case UNSUPPORTED_TYPE, INVALID_SOURCE -> DocumentIngestionMetrics.Reason.TYPE_MISMATCH;
                case DEADLINE -> DocumentIngestionMetrics.Reason.TIMEOUT;
                case CANCELLED, UNAVAILABLE, INVALID_CONTEXT -> DocumentIngestionMetrics.Reason.PROCESSING;
            };
            metrics.recordEvent(DocumentIngestionMetrics.Stage.VALIDATION, reason.isRejectedRequest()
                    ? DocumentIngestionMetrics.Outcome.REJECTED : DocumentIngestionMetrics.Outcome.FAILED, reason);
        } else {
            metrics.recordEvent(DocumentIngestionMetrics.Stage.VALIDATION,
                    DocumentIngestionMetrics.Outcome.ACCEPTED, DocumentIngestionMetrics.Reason.NONE);
        }
        return result;
    }

    private RecordingInspector.Result inspectRecording(MultipartFile file, int audioStream, Instant deadline) {
        if (TransactionSynchronizationManager.isActualTransactionActive() || audioStream < 0 || deadline == null) {
            return Failure.INVALID_CONTEXT;
        }
        try {
            if (file == null || file.isEmpty()) {
                return Failure.INVALID_UPLOAD;
            }
            Format format = recordingFormat(file.getOriginalFilename());
            String declared = file.getContentType();
            if (!recordingMime.allows(format, declared)) {
                return Failure.UNSUPPORTED_TYPE;
            }
            var request = new RecordingInspector.Request(format, declared.strip().toLowerCase(Locale.ROOT),
                    audioStream, deadline);
            try (var input = file.getInputStream()) {
                return Objects.requireNonNull(recordingInspector.inspect(request, input));
            }
        } catch (IOException | RuntimeException unavailable) {
            // Multipart and filesystem exceptions may contain private filenames and paths.
            return Failure.UNAVAILABLE;
        }
    }

    private static Format recordingFormat(String filename) {
        if (filename == null || filename.indexOf('\0') >= 0) {
            return null;
        }
        String name = filename.strip().toLowerCase(Locale.ROOT);
        for (Format format : Format.values()) {
            if (name.endsWith("." + format.name().toLowerCase(Locale.ROOT))) {
                return format;
            }
        }
        return null;
    }

    @Override
    public void validateFileUpload(MultipartFile file, String chunkingStrategy, Integer maxChunkSize) {
        try {
            // Validate file is provided
            if (file == null) {
                throw new IllegalArgumentException("No file provided");
            }

            // Validate file is not empty
            if (file.isEmpty()) {
                throw new IllegalArgumentException("File is empty");
            }

            // Reject based on metadata before opening a stream. The staging service then
            // enforces the same cap while copying because multipart metadata is untrusted.
            if (file.getSize() > limits.getMaxUploadBytes()) {
                throw new DocumentUploadLimitExceededException();
            }

            // Validate chunk size if provided
            if (maxChunkSize != null && (maxChunkSize < MIN_CHUNK_SIZE || maxChunkSize > MAX_CHUNK_SIZE)) {
                throw new IllegalArgumentException("Invalid chunk size: must be between " + MIN_CHUNK_SIZE + " and " + MAX_CHUNK_SIZE);
            }

            // Validate chunking strategy if provided
            if (chunkingStrategy != null) {
                try {
                    ProcessDocumentRequest.ChunkingStrategy.valueOf(chunkingStrategy.toUpperCase());
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Invalid chunking strategy: " + chunkingStrategy);
                }
            }
            metrics.recordEvent(
                    DocumentIngestionMetrics.Stage.VALIDATION,
                    DocumentIngestionMetrics.Outcome.ACCEPTED,
                    DocumentIngestionMetrics.Reason.NONE);
        } catch (RuntimeException failure) {
            DocumentIngestionMetrics.Reason reason = DocumentIngestionMetrics.Reason.from(failure);
            metrics.recordEvent(
                    DocumentIngestionMetrics.Stage.VALIDATION,
                    reason.isRejectedRequest()
                            ? DocumentIngestionMetrics.Outcome.REJECTED
                            : DocumentIngestionMetrics.Outcome.FAILED,
                    reason);
            throw failure;
        }
    }

    @Override
    public void validateReprocessRequest(ProcessDocumentRequest request) {
        try {
            if (request == null) {
                throw new IllegalArgumentException("Request cannot be null");
            }

            if (request.getMaxChunkSize() != null &&
                    (request.getMaxChunkSize() < MIN_CHUNK_SIZE || request.getMaxChunkSize() > MAX_CHUNK_SIZE)) {
                throw new IllegalArgumentException("Invalid chunk size: must be between " + MIN_CHUNK_SIZE + " and " + MAX_CHUNK_SIZE);
            }

            if (request.getChunkingStrategy() == null) {
                throw new IllegalArgumentException("Chunking strategy cannot be null");
            }
            metrics.recordEvent(
                    DocumentIngestionMetrics.Stage.VALIDATION,
                    DocumentIngestionMetrics.Outcome.ACCEPTED,
                    DocumentIngestionMetrics.Reason.NONE);
        } catch (RuntimeException failure) {
            DocumentIngestionMetrics.Reason reason = DocumentIngestionMetrics.Reason.from(failure);
            metrics.recordEvent(
                    DocumentIngestionMetrics.Stage.VALIDATION,
                    reason.isRejectedRequest()
                            ? DocumentIngestionMetrics.Outcome.REJECTED
                            : DocumentIngestionMetrics.Outcome.FAILED,
                    reason);
            throw failure;
        }
    }

    @Override
    public boolean isSupportedFileType(String contentType) {
        return contentType != null && (
                contentType.equals("application/pdf") ||
                        contentType.equals("application/epub+zip") ||
                        contentType.equals("text/plain")
        );
    }
}
