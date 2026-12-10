package uk.gegc.quizmaker.features.live.application;

import java.util.UUID;

public interface LiveEventSubscription {
    String ENABLED = "quizmaker.live.sse.enabled";

    Runnable participant(UUID sessionId, String accessToken, String grant, Sink sink);

    Runnable host(UUID quizId, UUID sessionId, String accessToken, Sink sink);

    interface Sink {
        void ready();
        void keepAlive();
        void event(LiveEventTransport.Event event);
        void close();
    }
}
