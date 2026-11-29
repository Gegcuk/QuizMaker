package uk.gegc.quizmaker.features.result.application;

import java.util.Optional;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService;
import uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;

/** Requires the participant projection transaction; rechecks current RESULT access independently. */
public interface ParticipantResultService {
    /** @throws ResultReleaseException with RETRYABLE when a deadlock prevents the read */
    Optional<ParticipantResultView> read(AttemptReadFactsService.Facts facts);
}
