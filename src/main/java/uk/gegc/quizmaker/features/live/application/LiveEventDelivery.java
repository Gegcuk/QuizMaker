package uk.gegc.quizmaker.features.live.application;

public interface LiveEventDelivery {
    int MAX_BATCH_SIZE = 100;

    /** Runs outside a caller-owned transaction. Returns the number of head records processed. */
    int deliverBatch(int batchSize);
}
