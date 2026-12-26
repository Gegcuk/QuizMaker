package uk.gegc.quizmaker.features.assignment.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.ProblemDetail;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Result;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublicationException;
import uk.gegc.quizmaker.features.assignment.domain.model.FormalExamPolicy;
import uk.gegc.quizmaker.features.result.domain.model.disclosure.ResultDisclosure.Category;
import uk.gegc.quizmaker.features.result.domain.model.release.ReleaseConfiguration.Trigger;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class AssignmentPublishDto {
    private AssignmentPublishDto() { }

    @Schema(name = "PublishAssignmentRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record Request(
            @NotNull @Positive @Schema(description = "Current assignment version returned by the draft API.")
            Long expectedVersion
    ) { }

    @Schema(name = "AssignmentPublicationSummary", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record View(
            @NotNull UUID assignmentId,
            @NotNull UUID publicationId,
            @Positive @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "Assignment version recorded at acknowledgement, including on exact replay.") long version,
            @Positive @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
                    description = "Number of this immutable published version within the assignment.") int publicationNumber,
            @NotNull UUID quizRevisionId,
            @NotNull @Schema(description = "UTC publication time, in ISO 8601 format.") Instant publishedAt,
            @NotNull @Schema(description = "Empty when publication validation succeeds.") List<ValidationFinding> validationFindings,
            @JsonInclude(JsonInclude.Include.NON_NULL) PublishedExam formalExam
    ) {
        static View from(Result result) {
            var snapshot = result.captured().snapshot();
            return new View(snapshot.assignmentId(), snapshot.id(), result.version(), snapshot.version(),
                    snapshot.definition().quizRevisionId(), snapshot.recordedAt(), List.of(),
                    PublishedExam.from(snapshot.definition().policy().formalExam(), snapshot.definition().availability().closesAt()));
        }

        @Override public String toString() { return "AssignmentPublicationSummary[redacted]"; }
    }

    @Schema(name = "AssignmentPublicationFinding")
    public enum ValidationFinding { INVALID_REFERENCE, RELEASE_RULE_REQUIRED, CONFLICTING_RELEASE_RULES, INVALID_RELEASE_RULE,
        RELEASE_BEFORE_EXAM_CLOSE, INVALID_EXAM_BANK, ATTEMPT_POLICY_FIXED, MANUAL_RELEASE_REQUIRES_ORGANIZATION,
        CAPACITY_FIXED }

    @Schema(name = "PublishedFormalExam", description = "FORMAL_EXAM/v1 uses a precomputed RANDOM_COUNT form, sequential one-at-a-time delivery, answer before next, no skip or backtracking, binary points, no pause or grace and detailed review disabled.")
    public record PublishedExam(@NotNull String presetId, int presetVersion, int questionCount,
            @NotNull String selectionVersion, int durationSeconds, int passBasisPoints, long attemptLimit,
            long cooldownSeconds, @NotNull String examTimeZone, @NotNull Instant closesAt, @NotNull PublishedRelease release,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean earlyScore,
            @JsonInclude(JsonInclude.Include.NON_NULL) AssignmentDraftDto.CertificateSettings certificate) {
        static PublishedExam from(FormalExamPolicy policy, Instant close) {
            if (policy == null) return null;
            return new PublishedExam(FormalExamPolicy.REFERENCE.id(), FormalExamPolicy.REFERENCE.version(),
                    FormalExamPolicy.RULES.questionCount(), FormalExamPolicy.RULES.selectionVersion(), FormalExamPolicy.RULES.durationSeconds(),
                    FormalExamPolicy.RULES.passBasisPoints(), policy.attemptLimit(), policy.cooldownSeconds(), policy.examTimeZone(),
                    close, PublishedRelease.from(policy.release()), policy.earlyScore(),
                    AssignmentDraftDto.CertificateSettings.from(policy.certificate()));
        }
    }

    @Schema(name = "PublishedFormalExamRelease")
    public record PublishedRelease(@NotNull UUID configurationId, long publicationVersion, int ruleVersion,
            @NotNull FormalExamPolicy.Source source, @NotNull Trigger trigger, @NotNull Set<Category> categories,
            @JsonInclude(JsonInclude.Include.NON_NULL) ReleaseSchedule schedule) {
        static PublishedRelease from(FormalExamPolicy.ReleaseBinding binding) {
            var rule = binding.rule();
            var schedule = rule.schedule();
            return new PublishedRelease(binding.configurationId(), binding.publicationVersion(), rule.version(),
                    binding.source(), rule.triggers().iterator().next(), rule.categories(), schedule == null ? null
                    : new ReleaseSchedule(schedule.instant(), schedule.localTime(), schedule.zoneId(), schedule.offset().getId()));
        }
    }

    @Schema(name = "PublishedFormalExamReleaseSchedule")
    public record ReleaseSchedule(@NotNull Instant instant, @NotNull LocalDateTime localTime,
            @NotNull String zoneId, @NotNull String offset) { }

    @Schema(name = "FormalExamReleaseTimeFinding")
    public record ReleaseTimeFinding(@NotNull String field, @NotNull OffsetDateTime earliestReleaseAt,
            @NotNull String examTimeZone) { }

    @Schema(name = "AssignmentPublicationValidationProblem")
    public static final class ValidationProblem extends ProblemDetail {
        private final ValidationFinding finding;
        private final ReleaseTimeFinding releaseTimeFinding;

        ValidationProblem(ProblemDetail problem, AssignmentPublicationException failure) {
            super(problem);
            if (failure != null && failure.reason() == AssignmentPublicationException.Reason.CAPACITY_FIXED) {
                finding = ValidationFinding.CAPACITY_FIXED;
            } else {
                finding = failure == null || failure.finding() == null ? ValidationFinding.INVALID_REFERENCE
                        : ValidationFinding.valueOf(failure.finding().name());
            }
            releaseTimeFinding = failure == null || failure.earliestReleaseAt() == null ? null
                    : new ReleaseTimeFinding("release.schedule.localTime", failure.earliestReleaseAt(), failure.examTimeZone());
        }

        @NotNull
        @Schema(description = "Safe validation codes without private source or audience details.")
        public List<ValidationFinding> getValidationFindings() {
            return List.of(finding);
        }

        @JsonInclude(JsonInclude.Include.NON_NULL)
        public ReleaseTimeFinding getReleaseTimeFinding() { return releaseTimeFinding; }
    }
}
