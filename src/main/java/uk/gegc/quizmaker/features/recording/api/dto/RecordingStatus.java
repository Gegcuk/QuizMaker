package uk.gegc.quizmaker.features.recording.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Private recording snapshot. Absent optional fields do not grant actions. "
        + "A transcriptId always means delivered, including while awaiting separate quiz consent.")
public record RecordingStatus(
        @Schema(requiredMode = REQUIRED) UUID recordingId,
        @Schema(requiredMode = REQUIRED) UUID sourceRevisionId,
        @Schema(requiredMode = REQUIRED, minimum = "0", description = "Committed stage version for this revision")
        long stageVersion,
        @Schema(requiredMode = REQUIRED) State state,
        @Schema(requiredMode = REQUIRED, description = "Original upload plus 24 hours in UTC. Exclusive for "
                + "unconfirmed use only. Never expires a running stage or delivered transcript.") Instant expiresAt,
        @Schema(description = "Remaining exclusive reuse deadline after definitive failure. Fresh consent required.")
        Instant reuseUntil,
        @Schema(requiredMode = REQUIRED, description = "Safe choices only while track selection is required")
        List<AudioTrack> tracks,
        @Schema(description = "Original transcription offer, unchanged after top-up or rate changes")
        Price transcriptionOffer,
        @Schema(description = "Opaque reference to the retained owner-readable transcript") UUID transcriptId,
        @Schema(description = "Exact separate offer for an eligible quiz creator only") Price generationOffer,
        @Schema(requiredMode = REQUIRED, description = "Available next steps. Commands must recheck access and state.")
        List<Action> actions) {

    public enum State {
        INSPECTING, TRACK_SELECTION_REQUIRED, AWAITING_TRANSCRIPTION_CONFIRMATION, INSUFFICIENT_FUNDS,
        INVALID_SOURCE, PROCESSING_UNAVAILABLE, TRANSCRIBING, PROVIDER_UNAVAILABLE, PUBLISHING,
        RECONCILIATION_PENDING, CANCELLED, DEFINITIVE_FAILURE, EXPIRED, DELIVERED, AWAITING_GENERATION_CONFIRMATION
    }

    public enum Action { SELECT_TRACK, TOP_UP, CONFIRM_TRANSCRIPTION, CONFIRM_GENERATION }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "RecordingAudioTrack")
    public record AudioTrack(
            @Schema(requiredMode = REQUIRED, minimum = "0", description = "Zero-based stream on this revision")
            int stream,
            @Schema(description = "Normalized language code if known", pattern = "^[a-z]{2,3}$") String language) {
        @Override public String toString() { return "RecordingAudioTrack[redacted]"; }
    }

    @Schema(name = "RecordingPrice")
    public record Price(@Schema(requiredMode = REQUIRED) UUID offerId,
                        @Schema(requiredMode = REQUIRED, minimum = "1", description = "Whole internal billing tokens")
                        long tokens) {
        @Override public String toString() { return "RecordingPrice[redacted]"; }
    }

    @Override public String toString() { return "RecordingStatus[redacted]"; }
}
