package uk.gegc.quizmaker.features.quiz.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.net.URI;

@Schema(description = "Problem detail returned when the shared quiz-generation start allowance is exhausted.")
public record QuizGenerationRateLimitProblem(URI type, String title, int status, String detail, URI instance,
        @Schema(description = "Whole seconds until the allowance window expires, rounded up.", minimum = "1", maximum = "60")
        long retryAfterSeconds) { }
