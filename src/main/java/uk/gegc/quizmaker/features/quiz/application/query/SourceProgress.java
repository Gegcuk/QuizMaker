package uk.gegc.quizmaker.features.quiz.application.query;

import uk.gegc.quizmaker.features.quiz.domain.model.GenerationStatus;
import uk.gegc.quizmaker.features.quiz.domain.model.QuizGenerationJob;
import uk.gegc.quizmaker.features.recording.api.dto.RecordingStatus;

import java.util.Objects;
import java.util.UUID;

/**
 * One authorized observation, never a command receipt. Only a real generation job has
 * measurable task progress. Finishing a source step says nothing about starting the next one.
 */
public sealed interface SourceProgress {
    enum Step { FETCH, RECORDING_INTAKE, TRANSCRIPTION, GENERATION_CONFIRMATION, GENERATION }
    enum Activity { QUEUED, RUNNING, ACTION_REQUIRED, UNAVAILABLE, RECONCILING, SUCCEEDED, FAILED, CANCELLED, EXPIRED }

    Step step();
    Activity activity();

    enum FetchState { FETCHING, FETCHED, INVALID_SOURCE, UNAVAILABLE }

    record Fetch(UUID fetchId, UUID sourceRevisionId, long stageVersion, FetchState state) implements SourceProgress {
        public Fetch {
            Objects.requireNonNull(fetchId);
            Objects.requireNonNull(sourceRevisionId);
            Objects.requireNonNull(state);
            if (stageVersion < 0) throw new IllegalArgumentException("Invalid fetch version");
        }

        @Override public Step step() { return Step.FETCH; }

        @Override public Activity activity() {
            return switch (state) {
                case FETCHING -> Activity.RUNNING;
                case FETCHED -> Activity.SUCCEEDED;
                case INVALID_SOURCE -> Activity.FAILED;
                case UNAVAILABLE -> Activity.UNAVAILABLE;
            };
        }

        @Override public String toString() { return "FetchProgress[redacted]"; }
    }

    /** Preserve the exact owner-visible state, offers, deadlines and actions from the recording query. */
    record Recording(RecordingStatus status) implements SourceProgress {
        public Recording {
            Objects.requireNonNull(status);
            Objects.requireNonNull(status.state());
        }

        @Override public Step step() {
            return switch (status.state()) {
                case INSPECTING, TRACK_SELECTION_REQUIRED, INVALID_SOURCE, PROCESSING_UNAVAILABLE, EXPIRED ->
                        Step.RECORDING_INTAKE;
                case AWAITING_TRANSCRIPTION_CONFIRMATION, INSUFFICIENT_FUNDS, TRANSCRIBING, PROVIDER_UNAVAILABLE,
                        PUBLISHING, RECONCILIATION_PENDING, CANCELLED, DEFINITIVE_FAILURE, DELIVERED -> Step.TRANSCRIPTION;
                case AWAITING_GENERATION_CONFIRMATION -> Step.GENERATION_CONFIRMATION;
            };
        }

        @Override public Activity activity() {
            return switch (status.state()) {
                case INSPECTING, TRANSCRIBING, PUBLISHING -> Activity.RUNNING;
                case TRACK_SELECTION_REQUIRED, AWAITING_TRANSCRIPTION_CONFIRMATION, INSUFFICIENT_FUNDS,
                        AWAITING_GENERATION_CONFIRMATION -> Activity.ACTION_REQUIRED;
                case PROCESSING_UNAVAILABLE, PROVIDER_UNAVAILABLE -> Activity.UNAVAILABLE;
                case RECONCILIATION_PENDING -> Activity.RECONCILING;
                case INVALID_SOURCE, DEFINITIVE_FAILURE -> Activity.FAILED;
                case CANCELLED -> Activity.CANCELLED;
                case EXPIRED -> Activity.EXPIRED;
                case DELIVERED -> Activity.SUCCEEDED;
            };
        }

        @Override public String toString() { return "RecordingProgress[redacted]"; }
    }

    record Generation(UUID jobId, GenerationStatus status, double progressPercentage) implements SourceProgress {
        public Generation {
            Objects.requireNonNull(jobId);
            Objects.requireNonNull(status);
            progressPercentage = QuizGenerationJob.normalizeProgressPercentageForStatus(progressPercentage, status);
        }

        @Override public Step step() { return Step.GENERATION; }

        @Override public Activity activity() {
            return switch (status) {
                case PENDING -> Activity.QUEUED;
                case PROCESSING -> Activity.RUNNING;
                case FAILED -> Activity.FAILED;
                case CANCELLED -> Activity.CANCELLED;
                case COMPLETED -> Activity.SUCCEEDED;
            };
        }

        @Override public String toString() { return "GenerationProgress[redacted]"; }
    }
}
