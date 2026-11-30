package uk.gegc.quizmaker.features.assignment.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.ProblemDetail;
import uk.gegc.quizmaker.features.assignment.domain.model.AssignmentPublication.Result;

import java.time.Instant;
import java.util.List;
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
            @NotNull @Schema(description = "Empty when publication validation succeeds.") List<ValidationFinding> validationFindings
    ) {
        static View from(Result result) {
            var snapshot = result.captured().snapshot();
            return new View(snapshot.assignmentId(), snapshot.id(), result.version(), snapshot.version(),
                    snapshot.definition().quizRevisionId(), snapshot.recordedAt(), List.of());
        }

        @Override public String toString() { return "AssignmentPublicationSummary[redacted]"; }
    }

    @Schema(name = "AssignmentPublicationFinding")
    public enum ValidationFinding { INVALID_REFERENCE }

    @Schema(name = "AssignmentPublicationValidationProblem")
    public static final class ValidationProblem extends ProblemDetail {
        ValidationProblem(ProblemDetail problem) {
            super(problem);
        }

        @NotNull
        @Schema(description = "Safe validation codes without private source or audience details.")
        public List<ValidationFinding> getValidationFindings() {
            return List.of(ValidationFinding.INVALID_REFERENCE);
        }
    }
}
