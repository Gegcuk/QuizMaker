package uk.gegc.quizmaker.features.result.application;

import java.util.Optional;
import uk.gegc.quizmaker.features.attempt.application.AttemptAccessService;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView;
import uk.gegc.quizmaker.features.result.domain.model.ResultReleaseException;

/** Requires the participant projection transaction; rechecks current RESULT access independently. */
public interface ParticipantResultService {
    /** @throws ResultReleaseException with RETRYABLE when a deadlock prevents the read */
    Optional<ParticipantResultView> read(AttemptReadFactsService.Facts facts);

    /** Section details disclose the published total without expanding review to undelivered items. */
    Optional<ParticipantResultView> readSection(AttemptAccessService.Access view, PolicyResolution snapshot, int itemCount);
}
