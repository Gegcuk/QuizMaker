package uk.gegc.quizmaker.features.live.application;

import uk.gegc.quizmaker.features.live.domain.model.LiveSession;
import uk.gegc.quizmaker.features.live.domain.model.LiveSession.Settings;

import java.util.UUID;

/** Host lifecycle only. Start establishes session state, leaving round progression to Live rounds. */
public interface LiveSessionService {
    LiveSession create(Create command);

    LiveSession start(Start command);

    LiveSession read(UUID quizId, UUID sessionId);

    record Create(UUID quizId, UUID revisionId, UUID commandId, Settings settings) { }

    record Start(UUID quizId, UUID sessionId, UUID commandId, long expectedVersion) { }
}
