package uk.gegc.quizmaker.features.attempt.api;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.ProblemDetail;

@Schema(description = "RFC 7807 start error with a bounded code.")
public final class PublicPracticeStartProblem extends ProblemDetail {
    private final String code;

    public PublicPracticeStartProblem(ProblemDetail detail, String code) {
        super(detail);
        this.code = code;
    }

    public String getCode() { return code; }
}
