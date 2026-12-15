package uk.gegc.quizmaker.features.conversion.application;

import java.io.InputStream;

/** Select one recording converter for an authorized stage. The caller owns the stream. */
@FunctionalInterface
public interface RecordingConversionService {
    RecordingConverter.Conversion convertRecording(RecordingConverter.Stage stage, InputStream input,
                                                    RecordingConverter.StagePlan plan);
}
