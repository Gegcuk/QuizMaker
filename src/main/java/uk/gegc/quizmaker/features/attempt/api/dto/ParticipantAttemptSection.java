package uk.gegc.quizmaker.features.attempt.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.ClockStatus;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService.TimingView;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionProgress.Phase;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "ParticipantAttemptSection", description = "Saved section progress and authorized case passages. No future section or item IDs.")
public record ParticipantAttemptSection(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0") long sectionVersion,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Phase phase,
        @Schema(description = "ID of the open section or requested closed section. The default waiting view omits it.") UUID sectionId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "True for closed-item readback. No working position or answer authority is returned.") boolean readOnly,
        @Schema(minimum = "0", description = "Present when requesting first delivery is allowed. Send with sectionVersion to navigation/next. Zero means no prior cursor.") Long firstDeliveryNavigationVersion,
        @Schema(description = "Authoritative section clock. Absent for an untimed section or closed-item readback.") SectionClock sectionTiming,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Saved case order. Passages reference only items present in the response.") List<CasePassage> cases,
        @Schema(description = "Stable instructions for the delivered section's presentation. Present only with authorized section items.")
        SectionSemantics accessibility) {

    public ParticipantAttemptSection { cases = List.copyOf(cases); }

    @Schema(name = "ParticipantSectionSemantics", description = "Use the enclosing sectionId as the stable heading association. The instruction code is for client localization.")
    public record SectionSemantics(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instruction instruction,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "The participant view has no disclosed authored section label.", allowableValues = "UNAVAILABLE")
            ParticipantAnswerSemantics.LabelAvailability labelAvailability) {
        public enum Instruction { SECTION_CONTENT, CLOSED_SECTION_READBACK }
    }

    @Schema(name = "ParticipantCasePassage", description = "Exact text captured for this published case. Source and grading data are omitted.")
    public record CasePassage(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID caseId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") int version,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String text,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<UUID> formItemIds) {
        public CasePassage { formItemIds = List.copyOf(formItemIds); }
        @Override public String toString() { return "ParticipantCasePassage"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "ParticipantSectionClock", description = "Saved section clock. Instants are UTC. Expiry does not imply that processing has committed.")
    public record SectionClock(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) ClockStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant serverTime,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant startsAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant effectiveDeadline,
            Instant breakEndsAt) {
        public static SectionClock from(TimingView timing) {
            return timing == null ? null : new SectionClock(timing.status(), timing.serverTime(), timing.startsAt(),
                    timing.effectiveDeadline(), timing.breakEndsAt());
        }
    }
}
