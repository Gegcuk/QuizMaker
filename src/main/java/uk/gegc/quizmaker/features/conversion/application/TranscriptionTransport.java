package uk.gegc.quizmaker.features.conversion.application;

import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Request;
import uk.gegc.quizmaker.features.conversion.application.MediaTranscriptionService.Result;
import uk.gegc.quizmaker.features.conversion.application.PreparedAudioSource.Format;

/** Provider-specific limits and a single physical exchange after the stage grants a permit. */
public interface TranscriptionTransport {
    boolean configured();

    boolean supports(Request request);

    Result send(Request request, Format format, byte[] bytes);
}
