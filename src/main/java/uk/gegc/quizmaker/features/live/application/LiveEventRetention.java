package uk.gegc.quizmaker.features.live.application;

/** Internal cleanup of raw outbox events. Each poll owns one bounded transaction. */
public interface LiveEventRetention {
    int RETENTION_DAYS = 90;
    int MAX_BATCH_SIZE = 100;

    int poll(int batchSize);
}
