package uk.gegc.quizmaker.features.learning.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.DiscriminatorMapping;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseRequest.*;
import uk.gegc.quizmaker.features.attempt.api.dto.AcceptResponseRequest.Response;
import uk.gegc.quizmaker.features.attempt.api.dto.AttemptFormResponse;
import uk.gegc.quizmaker.features.learning.application.*;
import uk.gegc.quizmaker.features.learning.domain.model.*;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Wire types for online Learning sessions. */
public final class LearningSessionApi {
    private LearningSessionApi() { }
    public enum SourceKind { QUIZ_REVISION, NESTED_SET }
    public enum Action { READ_SESSION, RESPOND }

    @Schema(name = "LearningSessionSource", oneOf = {SourceRef.class, SetSourceRef.class}, discriminatorProperty = "kind",
            discriminatorMapping = {@DiscriminatorMapping(value = "QUIZ_REVISION", schema = SourceRef.class),
                    @DiscriminatorMapping(value = "NESTED_SET", schema = SetSourceRef.class)})
    public sealed interface SessionSource permits SourceRef, SetSourceRef { }

    static final class SessionSourceDeserializer extends JsonDeserializer<SessionSource> {
        @Override public SessionSource deserialize(JsonParser input, DeserializationContext context) throws IOException {
            JsonNode source = context.readTree(input);
            return switch (source.path("kind").asText()) {
                case "QUIZ_REVISION" -> input.getCodec().treeToValue(source, SourceRef.class);
                case "NESTED_SET" -> {
                    var version = source.path("version");
                    LearningSessionException.require(source.size() == 3 && source.path("setId").isTextual()
                            && version.isIntegralNumber() && version.canConvertToInt(), LearningSessionException.Reason.INVALID_INPUT);
                    yield input.getCodec().treeToValue(source, SetSourceRef.class);
                }
                default -> throw new LearningSessionException(LearningSessionException.Reason.INVALID_INPUT);
            };
        }
    }

    @Schema(name = "LearningQuizSource")
    public record SourceRef(@NotNull @Schema(allowableValues = "QUIZ_REVISION") SourceKind kind,
                            @NotNull UUID quizId, @NotNull UUID quizRevisionId,
                            @Positive int revisionSchemaVersion) implements SessionSource {
        LearningSession.Source domain() {
            LearningSessionException.require(kind == SourceKind.QUIZ_REVISION, LearningSessionException.Reason.INVALID_INPUT);
            return new LearningSession.Source(1, quizId, quizRevisionId, revisionSchemaVersion);
        }
        static SourceRef from(LearningSession.Source s) {
            return new SourceRef(SourceKind.QUIZ_REVISION, s.quizId(), s.quizRevisionId(), s.revisionSchemaVersion());
        }
    }

    @Schema(name = "LearningNestedSetSource", description = "Private set owned by the authenticated learner. Requires the nested-session opt-in for a new start.")
    public record SetSourceRef(@NotNull @Schema(allowableValues = "NESTED_SET") SourceKind kind, @NotNull UUID setId,
                               @NotNull @Schema(minimum = "1", maximum = "1") Integer version) implements SessionSource {
        UUID checkedId() {
            LearningSessionException.require(kind == SourceKind.NESTED_SET && setId != null, LearningSessionException.Reason.INVALID_INPUT);
            LearningSessionException.require(version != null && version == 1, LearningSessionException.Reason.UNSUPPORTED_VERSION);
            return setId;
        }
        @Override public String toString() { return "LearningNestedSetSource[redacted]"; }
    }

    @Schema(name = "LearningConfiguration", description = "Exact supported configuration; unknown versions are rejected.")
    public record Configuration(@NotBlank @Schema(example = "fsrs/v1") String strategy, @Positive int version) {
        void verify() {
            LearningSessionException.require("fsrs/v1".equals(strategy) && version == 1,
                    LearningSessionException.Reason.UNSUPPORTED_VERSION);
        }
    }

    @Schema(name = "EnrollLearningItemsRequest")
    public record EnrollRequest(@NotNull UUID commandId, @NotNull @Valid SourceRef source,
                                @NotNull @Valid Configuration configuration,
                                @NotEmpty List<@NotNull UUID> questionRevisionIds) { }

    @Schema(name = "StartLearningSessionRequest")
    public record StartRequest(@NotNull UUID commandId,
                               @NotNull @Valid @JsonDeserialize(using = SessionSourceDeserializer.class) SessionSource source,
                               @NotNull @Valid Configuration configuration,
                               @Positive @Schema(description = "Maximum due or history items within the configured bound. Use 1 with selection.") int limit,
                               @Valid @Schema(description = "Single enrolled question. Mutually exclusive with historySelection.") Selection selection,
                               @Valid @JsonInclude(JsonInclude.Include.NON_NULL)
                               @Schema(description = "Optional selection from personal history for QUIZ_REVISION only. Omit both selections for due items.")
                               HistorySelection historySelection) {
        public StartRequest(UUID commandId, SessionSource source, Configuration configuration, int limit, Selection selection) {
            this(commandId, source, configuration, limit, selection, null);
        }
        LearningStudyService.Start domain() {
            LearningSessionException.require(historySelection == null || selection == null && source instanceof SourceRef,
                    LearningSessionException.Reason.INVALID_INPUT);
            var quiz = source instanceof SourceRef single ? single.domain() : null;
            var set = source instanceof SetSourceRef nested ? nested.checkedId() : null;
            var mode = historySelection != null ? LearningReview.Mode.PRACTICE
                    : selection == null ? LearningReview.Mode.DUE : selection.mode().domain();
            var question = selection == null ? null : selection.questionRevisionId();
            var publication = selection == null || selection.publication() == null ? null : selection.publication().domain();
            return new LearningStudyService.Start(commandId, quiz, limit, mode, question, set, publication,
                    historySelection == null ? null : LearningHistorySelection.Mode.valueOf(historySelection.mode().name()));
        }
        @Override public String toString() { return "StartLearningSessionRequest[redacted]"; }
    }

    @Schema(name = "LearningExplicitSelection", description = "One enrolled question from this publication. EARLY requires an item not yet due; PRACTICE keeps the schedule unchanged.")
    public record Selection(@NotNull SelectionMode mode, @NotNull UUID questionRevisionId,
                            @Valid @Schema(description = "Required only with NESTED_SET. Exact publication of the selected question.") SourceRef publication) {
        public Selection(SelectionMode mode, UUID questionRevisionId) {
            this(mode, questionRevisionId, null);
        }
    }

    public enum SelectionMode {
        EARLY, PRACTICE;

        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static SelectionMode fromJson(JsonNode mode) {
            return switch (mode != null && mode.isTextual() ? mode.textValue() : "") {
                case "EARLY" -> EARLY;
                case "PRACTICE" -> PRACTICE;
                default -> throw new LearningSessionException(LearningSessionException.Reason.INVALID_INPUT);
            };
        }

        LearningReview.Mode domain() { return LearningReview.Mode.valueOf(name()); }
    }

    @Schema(name = "LearningHistorySelection", additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
            description = "Personal history for one exact publication. INCORRECT_ONLY uses released assessment mistakes. UNSEEN_ONLY excludes accepted assessment answers and saved Learning responses.")
    @JsonDeserialize(using = HistorySelectionDeserializer.class)
    public record HistorySelection(@NotNull HistorySelectionMode mode) { }

    public enum HistorySelectionMode { INCORRECT_ONLY, UNSEEN_ONLY }

    static final class HistorySelectionDeserializer extends JsonDeserializer<HistorySelection> {
        @Override public HistorySelection getNullValue(DeserializationContext context) {
            throw new LearningSessionException(LearningSessionException.Reason.INVALID_INPUT);
        }

        @Override public HistorySelection getAbsentValue(DeserializationContext context) { return null; }

        @Override public HistorySelection deserialize(JsonParser input, DeserializationContext context) throws IOException {
            LearningSessionException.require(input.isExpectedStartObjectToken() && input.nextToken() == JsonToken.FIELD_NAME
                            && "mode".equals(input.currentName()) && input.nextToken() == JsonToken.VALUE_STRING,
                    LearningSessionException.Reason.INVALID_INPUT);
            var mode = switch (input.getText()) {
                case "INCORRECT_ONLY" -> HistorySelectionMode.INCORRECT_ONLY;
                case "UNSEEN_ONLY" -> HistorySelectionMode.UNSEEN_ONLY;
                default -> throw new LearningSessionException(LearningSessionException.Reason.INVALID_INPUT);
            };
            LearningSessionException.require(input.nextToken() == JsonToken.END_OBJECT, LearningSessionException.Reason.INVALID_INPUT);
            return new HistorySelection(mode);
        }
    }

    @Schema(name = "RespondToLearningItemRequest", description = "Online answer and self-rating for the next saved item. Repeat the same command ID and input after response loss.")
    public record RespondRequest(@NotNull UUID commandId, @NotNull @Positive Long expectedSessionVersion,
                                 @NotNull UUID sourceItemId, @NotNull LearningSchedule.Rating rating,
                                 @NotNull @Valid @Schema(oneOf = {Single.class, Multiple.class, Truth.class, Ordering.class,
                                         Gaps.class, Open.class, Matching.class, Compliance.class}) Response response) {
        @Override public String toString() { return "RespondToLearningItemRequest[redacted]"; }
    }

    @Schema(name = "LearningResponseAcknowledgement")
    public record Acknowledgement(UUID sessionId, UUID commandId, UUID sourceItemId, long sessionVersion,
                                  int reviewedItems, boolean completed,
                                  @Schema(nullable = true, description = "Next item in saved presentation order, or null at completion.") UUID nextItemId,
                                  @Schema(nullable = true, description = "Next scheduled review of the answered question in UTC. Null for extra practice or completion of a finite custom plan; read the plan cycle for its explicit completed state.") Instant nextDueAt) {
        static Acknowledgement from(LearningReview.Acknowledgement ack) {
            var progress = ack.progress();
            return new Acknowledgement(ack.sessionId(), ack.commandId(), ack.sourceItemId(), progress.version(),
                    progress.reviewedItems(), progress.completed(), progress.nextItemId(), ack.nextDueAt());
        }
    }

    @Schema(name = "EnrolledLearningItem")
    public record Cycle(UUID questionRevisionId, UUID cycleId, long cycleVersion) { }

    @Schema(name = "EnrollLearningItemsResponse")
    public record Enrolled(SourceRef source, List<Cycle> items) {
        static Enrolled from(LearningStudyService.Enrollment e) {
            return new Enrolled(SourceRef.from(e.source()), e.items().stream()
                    .map(i -> new Cycle(i.questionRevisionId(), i.cycleId(), i.cycleVersion())).toList());
        }
    }

    @Schema(name = "LearningSessionItem")
    public record Item(@Schema(description = "Item reference for this session's response command.") UUID sourceItemId,
                       UUID questionRevisionId, String responseContract, int responseVersion,
                       String questionText, AttemptFormResponse.Content content,
                       @JsonInclude(JsonInclude.Include.NON_NULL) SourceRef publication) { }

    @Schema(name = "LearningSessionView", description = "Ordered items from the saved online session. COMPLETED and SUPERSEDED are terminal; only COMPLETED means all items were answered or none were due.")
    public record View(UUID sessionId, UUID formId,
                       @JsonDeserialize(using = SessionSourceDeserializer.class) SessionSource source, LearningForm.Outcome outcome,
                       int reviewedItems, List<Action> allowedActions, List<Item> items, LearningReview.Mode mode,
                       long sessionVersion, boolean completed, @Schema(nullable = true) UUID nextItemId,
                       LearningReview.Status status) {
        static View from(LearningFormService.View view) {
            var form = view.form();
            var progress = view.progress();
            SessionSource source = form.setId() == null ? SourceRef.from(form.source())
                    : new SetSourceRef(SourceKind.NESTED_SET, form.setId(), 1);
            return new View(form.sessionId(), form.id(), source, form.outcome(),
                    progress.reviewedItems(), progress.status() != LearningReview.Status.ACTIVE ? List.of(Action.READ_SESSION)
                            : List.of(Action.READ_SESSION, Action.RESPOND), view.items().stream().map(row -> {
                        var item = row.item();
                        return new Item(item.reference(), item.questionRevisionId(), item.response().id(),
                                item.response().version(), row.questionText(), AttemptFormResponse.textContent(row.content()),
                                item.publication() == null ? null : SourceRef.from(item.publication()));
                    }).toList(), view.mode(), progress.version(), progress.completed(), progress.nextItemId(), progress.status());
        }
        @Override public String toString() { return "LearningSessionView[redacted]"; }
    }
}
