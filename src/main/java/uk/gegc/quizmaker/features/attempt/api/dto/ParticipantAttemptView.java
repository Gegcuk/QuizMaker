package uk.gegc.quizmaker.features.attempt.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.response.ItemFeedback;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewDisclosureReader.ContentVisibility;
import uk.gegc.quizmaker.features.attempt.application.ParticipantViewMediaReader.Availability;
import uk.gegc.quizmaker.features.attempt.domain.model.AttemptStatus;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "ParticipantAttemptView", description = "Versioned participant projection. Terminal categories require committed release. Active practice items may carry separately authorized feedback after acceptance. No subject IDs or private provenance. UTC times; no pagination, filtering or sorting.")
public record ParticipantAttemptView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Representation representation,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int schemaVersion,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID attemptId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID quizId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID quizRevisionId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID formId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") long stateVersion,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "1") int policyVersion,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AttemptLifecycle.Execution execution,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) AttemptLifecycle.AnswerCollection answerCollection,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant startedAt,
        @Schema(description = "Absent until collection is submitted. Does not establish grading or release.") Instant submittedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "UNTIMED preserves the original contract. TIMED has saved timingDetails; public timed activation requires separate conformance.") Timing timing,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "WITHHELD means no content disclosure proof is available; it is not a grading/result state. Items are absent when withheld.") ContentVisibility contentVisibility,
        @Schema(description = "Saved item/option order. Absent when content is withheld or review context was not requested.") List<Item> items,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Stable action codes for client labels and instructions. Advisory decisions only; every command reauthorizes.") List<AttemptCommands.Type> allowedActions,
        @Schema(description = "Absent until a matching release commits. Every nested category is independently authorized; include flags cannot grant access.")
        uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView result,
        @Schema(description = "Saved sequential position; absent for FREE. Does not imply an answer or a change to finality.") NavigationPosition navigation,
        @Schema(description = "Absent for UNTIMED; saved overall timing for TIMED. Additive web/iOS field; no client clock authority.") ParticipantAttemptTiming timingDetails,
        @Schema(description = "Present only for a supported branching attempt. Contains committed delivered form items only.") BranchProgress branchProgress,
        @Schema(description = "Captured language selection for an authorized translated practice view. Absent for original-only attempts or when content is withheld.") PracticeLanguage language,
        @Schema(description = "Present only for a sectioned delivery or closed-item readback.") ParticipantAttemptSection section,
        @Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED, accessMode = Schema.AccessMode.READ_ONLY,
                allowableValues = {"IN_PROGRESS", "COMPLETED"},
                description = "Optional display status on assessed attempt details. IN_PROGRESS follows the saved execution state; COMPLETED requires a recorded voluntary submission. Absent for expiry, unavailable matching evidence, and review responses. Use result for grading and release, and allowedActions for commands.")
        AttemptStatus legacyStatus
) {
    public enum Representation { POLICY_DRIVEN }
    public enum Timing { UNTIMED, TIMED }
    public ParticipantAttemptView {
        items = items == null ? null : List.copyOf(items); allowedActions = List.copyOf(allowedActions);
    }
    public ParticipantAttemptView(Representation representation, int schemaVersion, UUID attemptId, UUID quizId,
            UUID quizRevisionId, UUID formId, long stateVersion, int policyVersion, AttemptLifecycle.Execution execution,
            AttemptLifecycle.AnswerCollection answerCollection, Instant startedAt, Instant submittedAt, Timing timing,
            ContentVisibility contentVisibility, List<Item> items, List<AttemptCommands.Type> allowedActions,
            uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView result, NavigationPosition navigation,
            ParticipantAttemptTiming timingDetails, BranchProgress branchProgress, PracticeLanguage language,
            ParticipantAttemptSection section) {
        this(representation, schemaVersion, attemptId, quizId, quizRevisionId, formId, stateVersion, policyVersion,
                execution, answerCollection, startedAt, submittedAt, timing, contentVisibility, items, allowedActions,
                result, navigation, timingDetails, branchProgress, language, section, null);
    }

    public ParticipantAttemptView withLegacyStatus(AttemptStatus status) {
        return new ParticipantAttemptView(representation, schemaVersion, attemptId, quizId, quizRevisionId, formId,
                stateVersion, policyVersion, execution, answerCollection, startedAt, submittedAt, timing,
                contentVisibility, items, allowedActions, result, navigation, timingDetails, branchProgress, language,
                section, status);
    }

    public ParticipantAttemptView(Representation representation, int schemaVersion, UUID attemptId, UUID quizId,
            UUID quizRevisionId, UUID formId, long stateVersion, int policyVersion, AttemptLifecycle.Execution execution,
            AttemptLifecycle.AnswerCollection answerCollection, Instant startedAt, Instant submittedAt, Timing timing,
            ContentVisibility contentVisibility, List<Item> items, List<AttemptCommands.Type> allowedActions,
            uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView result, NavigationPosition navigation,
            ParticipantAttemptTiming timingDetails, BranchProgress branchProgress, PracticeLanguage language) {
        this(representation, schemaVersion, attemptId, quizId, quizRevisionId, formId, stateVersion, policyVersion,
                execution, answerCollection, startedAt, submittedAt, timing, contentVisibility, items, allowedActions,
                result, navigation, timingDetails, branchProgress, language, null);
    }
    public ParticipantAttemptView(Representation representation, int schemaVersion, UUID attemptId, UUID quizId,
            UUID quizRevisionId, UUID formId, long stateVersion, int policyVersion, AttemptLifecycle.Execution execution,
            AttemptLifecycle.AnswerCollection answerCollection, Instant startedAt, Instant submittedAt, Timing timing,
            ContentVisibility contentVisibility, List<Item> items, List<AttemptCommands.Type> allowedActions,
            uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView result, NavigationPosition navigation) {
        this(representation, schemaVersion, attemptId, quizId, quizRevisionId, formId, stateVersion, policyVersion, execution,
                answerCollection, startedAt, submittedAt, timing, contentVisibility, items, allowedActions, result, navigation, null, null, null);
    }
    public ParticipantAttemptView(Representation representation, int schemaVersion, UUID attemptId, UUID quizId,
            UUID quizRevisionId, UUID formId, long stateVersion, int policyVersion, AttemptLifecycle.Execution execution,
            AttemptLifecycle.AnswerCollection answerCollection, Instant startedAt, Instant submittedAt, Timing timing,
            ContentVisibility contentVisibility, List<Item> items, List<AttemptCommands.Type> allowedActions,
            uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView result) {
        this(representation, schemaVersion, attemptId, quizId, quizRevisionId, formId, stateVersion, policyVersion, execution,
                answerCollection, startedAt, submittedAt, timing, contentVisibility, items, allowedActions, result, null);
    }
    public ParticipantAttemptView(Representation representation, int schemaVersion, UUID attemptId, UUID quizId,
            UUID quizRevisionId, UUID formId, long stateVersion, int policyVersion, AttemptLifecycle.Execution execution,
            AttemptLifecycle.AnswerCollection answerCollection, Instant startedAt, Instant submittedAt, Timing timing,
            ContentVisibility contentVisibility, List<Item> items, List<AttemptCommands.Type> allowedActions) {
        this(representation, schemaVersion, attemptId, quizId, quizRevisionId, formId, stateVersion, policyVersion,
                execution, answerCollection, startedAt, submittedAt, timing, contentVisibility, items, allowedActions, null);
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "BranchParticipantProgress", description = "Ordered committed path without graph nodes, rules or future content.")
    public record BranchProgress(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") long formVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<UUID> deliveredFormItemIds,
            @Schema(description = "Absent when no current question remains.") UUID currentFormItemId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "The path reached a terminal node. Submission is explicit.") boolean terminalReady,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Whether a new next command is currently available. A command rechecks access and state.") boolean canAdvance) {
        public BranchProgress { deliveredFormItemIds = List.copyOf(deliveredFormItemIds); }
    }

    @Schema(name = "PracticeAttemptLanguage", description = "Language selection captured for this practice attempt. Language versions are independent of lifecycle versions.")
    public record PracticeLanguage(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = "[a-z]{2}", example = "es") String selected,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") long languageVersion,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Whether the current caller has permission to switch among captured languages.") boolean switchingAllowed,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<PracticeLanguageOption> options) {
        public PracticeLanguage { options = List.copyOf(options); }
    }

    @Schema(name = "PracticeAttemptLanguageOption")
    public record PracticeLanguageOption(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, pattern = "[a-z]{2}", example = "es") String language,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED, description = "Some questions use their original language under the captured author policy.") boolean mixed) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "ParticipantAttemptItem", description = "Original saved form-item identity and zero-based position. No source question/option keys.")
    public record Item(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0") int position,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = {"MCQ_SINGLE", "MCQ_MULTI", "TRUE_FALSE", "FILL_GAP", "ORDERING", "OPEN", "MATCHING", "COMPLIANCE", "HOTSPOT"}) QuestionType type,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String questionText,
                       @Schema(requiredMode = Schema.RequiredMode.REQUIRED, oneOf = {AttemptFormResponse.Choices.class,
                               AttemptFormResponse.TrueFalse.class, AttemptFormResponse.FillGap.class, AttemptFormResponse.Ordering.class, AttemptFormResponse.Open.class, AttemptFormResponse.Matching.class, AttemptFormResponse.Compliance.class, AttemptFormResponse.Hotspot.class})
                       AttemptFormResponse.Content content,
                       @Schema(description = "Top-level attachment when applicable. For HOTSPOT the image is in content.image.") Image image,
                       @Schema(description = "True only for a question shown in its original language in a captured mixed-language attempt.") Boolean originalLanguageFallback,
                       @Schema(description = "Present for enabled active personal practice only.") Practice practice) {
        public Item(UUID id, int position, QuestionType type, String questionText, AttemptFormResponse.Content content,
                    Image image, Boolean originalLanguageFallback) {
            this(id, position, type, questionText, content, image, originalLanguageFallback, null);
        }
        public Item withPractice(Practice value) {
            return new Item(id, position, type, questionText, content, image, originalLanguageFallback, value);
        }
        public Item(UUID id, int position, QuestionType type, String questionText, AttemptFormResponse.Content content, Image image) {
            this(id, position, type, questionText, content, image, null);
        }
        @JsonProperty(value = "accessibility", access = JsonProperty.Access.READ_ONLY)
        @Schema(accessMode = Schema.AccessMode.READ_ONLY, description = "Accessibility metadata for this visible form item.")
        public ParticipantAnswerSemantics accessibility() {
            return ParticipantAnswerSemantics.from(type, questionText, content);
        }

        @Override public String toString() { return "ParticipantAttemptItem[type=" + type + "]"; }
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "ParticipantPracticeState", description = "Only visible items. The server rechecks every action. No hint text is embedded.")
    public record Practice(boolean locked,
            @Schema(description = "True when the participant can answer this item through at least one enabled route. Batch submission requires ALL_AT_ONCE.")
            boolean canAnswer, boolean canRequestHint, boolean hintUsed, ItemFeedback feedback) {
        @Override public String toString() { return "ParticipantPracticeState"; }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "ParticipantAttemptImage", description = "Current display availability of the original bound image. UNAVAILABLE/RESTRICTED have no URL. Never changes answers, grades, identity or clocks.")
    public record Image(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) Availability availability,
                        @Schema(description = "Only present for AVAILABLE; never an authoring/external fallback.") String url) {
        @Override public String toString() { return "ParticipantAttemptImage[availability=" + availability + "]"; }
    }
    @Override public String toString() { return "ParticipantAttemptView"; }
}
