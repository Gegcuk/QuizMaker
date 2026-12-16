package uk.gegc.quizmaker.features.attempt.domain.model.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.*;

/** Only individually permitted fields. No raw revision, submitted payload or terminal total. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "PracticeItemFeedback", description = "Available after immutable acceptance in enabled personal practice. Absent categories are withheld or unavailable.")
public record ItemFeedback(Boolean correctness, @Schema(minimum = "0", maximum = "1") Integer score,
                           @Schema(minimum = "1", maximum = "1") Integer possible,
                           @Schema(oneOf = {Options.class, Truth.class, Gaps.class, Ordering.class}) Solution correctAnswer,
                           String explanation) {
    @com.fasterxml.jackson.annotation.JsonTypeInfo(use = com.fasterxml.jackson.annotation.JsonTypeInfo.Id.NAME,
            include = com.fasterxml.jackson.annotation.JsonTypeInfo.As.EXISTING_PROPERTY, property = "kind")
    @com.fasterxml.jackson.annotation.JsonSubTypes({
            @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Options.class, name = "OPTIONS"),
            @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Truth.class, name = "BOOLEAN"),
            @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Gaps.class, name = "GAPS"),
            @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Ordering.class, name = "ORDERED_ITEMS")})
    public sealed interface Solution permits Options, Truth, Gaps, Ordering { }
    @Schema(name = "PracticeOptionKey")
    public record Options(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<UUID> optionIds) implements Solution {
        public Options { optionIds = List.copyOf(optionIds); }
        @JsonProperty("kind") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "OPTIONS") public String kind() { return "OPTIONS"; }
        @Override public String toString() { return "PracticeOptionKey"; }
    }
    @Schema(name = "PracticeBooleanKey")
    public record Truth(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean answer) implements Solution {
        @JsonProperty("kind") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "BOOLEAN") public String kind() { return "BOOLEAN"; }
        @Override public String toString() { return "PracticeBooleanKey"; }
    }
    @Schema(name = "PracticeGapKey")
    public record Gap(int gapId, String answer) {
        @Override public String toString() { return "PracticeGapKey"; }
    }
    @Schema(name = "PracticeGapsKey")
    public record Gaps(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<Gap> answers) implements Solution {
        public Gaps { answers = List.copyOf(answers); }
        @JsonProperty("kind") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "GAPS") public String kind() { return "GAPS"; }
        @Override public String toString() { return "PracticeGapsKey"; }
    }
    @Schema(name = "PracticeOrderingKey")
    public record Ordering(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<UUID> itemIds) implements Solution {
        public Ordering { itemIds = List.copyOf(itemIds); }
        @JsonProperty("kind") @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "ORDERED_ITEMS") public String kind() { return "ORDERED_ITEMS"; }
        @Override public String toString() { return "PracticeOrderingKey"; }
    }
    @Override public String toString() { return "PracticeItemFeedback"; }
}
