package uk.gegc.quizmaker.features.conversion.application;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.conversion.domain.ConversionException;
import uk.gegc.quizmaker.features.conversion.domain.ConversionResult;
import uk.gegc.quizmaker.features.conversion.domain.DocumentConverter;
import uk.gegc.quizmaker.features.conversion.domain.UnsupportedFormatException;

import java.io.InputStream;
import java.util.List;
import java.util.Objects;

/**
 * Service for converting documents to text using appropriate converters.
 * Uses strategy pattern to delegate to specific converters.
 */
@Service("documentProcessConversionService")
@RequiredArgsConstructor
@Slf4j
public class DocumentConversionService implements RecordingConversionService {

    private final List<DocumentConverter> converters;
    private final MimeTypeDetector mimeTypeDetector;

    /**
     * Route an inspected recording outside a transaction. The caller owns the stream, the
     * original stage deadline and the plan. Only the adapter can consume a dispatch permit.
     * Return the converter's evidence unchanged, including any unresolved provider outcome.
     */
    @Override
    public RecordingConverter.Conversion convertRecording(RecordingConverter.Stage stage, InputStream input,
                                                          RecordingConverter.StagePlan plan) {
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(plan, "plan");

        boolean hasRecordingConverter = false;
        for (DocumentConverter converter : converters) {
            if (!(converter instanceof RecordingConverter recording)) {
                continue;
            }
            hasRecordingConverter = true;
            if (recording.supports(stage.mime())) {
                // The converter validates the format/MIME pair and audio track before dispatch.
                return recording.convert(stage, input, plan);
            }
        }
        return new RecordingConverter.Conversion(hasRecordingConverter
                ? RecordingConverter.Status.INVALID_SOURCE : RecordingConverter.Status.UNAVAILABLE, List.of());
    }

    /**
     * Converts document bytes to text using the appropriate converter.
     * 
     * @param originalName the original filename (used for format detection)
     * @param bytes the document bytes
     * @return ConversionResult containing the extracted text
     * @throws UnsupportedFormatException if no suitable converter is found
     * @throws ConversionException if conversion fails
     */
    public ConversionResult convert(String originalName, byte[] bytes) throws ConversionException {

        String mimeType = mimeTypeDetector.detectMimeType(originalName);
        DocumentConverter converter = findConverter(originalName);
        if (converter == null && mimeType != null) {
            converter = findConverter(mimeType);
        }
        if (converter == null) {
            throw new UnsupportedFormatException("No suitable converter found for: " + originalName);
        }
        
        return converter.convert(bytes);
    }

    /**
     * Finds the first converter that supports the given filename.
     * 
     * @param filenameOrMime the filename or MIME type
     * @return the suitable converter or null if none found
     */
    private DocumentConverter findConverter(String filenameOrMime) {
        return converters.stream()
                .filter(converter -> !(converter instanceof RecordingConverter))
                .filter(converter -> converter.supports(filenameOrMime))
                .findFirst()
                .orElse(null);
    }

    /**
     * Checks support for the byte-only route. A filename or MIME type cannot authorize a recording.
     * 
     * @param filenameOrMime the filename or MIME type to check
     * @return true if a suitable converter exists
     */
    public boolean isSupported(String filenameOrMime) {
        return findConverter(filenameOrMime) != null;
    }
}
