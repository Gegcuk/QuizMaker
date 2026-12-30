package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import uk.gegc.quizmaker.features.attempt.application.QuestionSelectionService;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelectionException;

import java.util.Locale;

/** Checks the selector's result before the canonical start consumes it. */
final class StartFormSelection {
    private final QuestionSelectionService selector;
    private final MeterRegistry metrics;

    StartFormSelection(QuestionSelectionService selector, MeterRegistry metrics) {
        this.selector = selector;
        this.metrics = metrics;
    }

    QuestionSelection.Result select(QuestionSelection.Input input) {
        var config = input.configuration();
        if (config.strategy() != QuestionSelection.Strategy.STRATIFIED) return selector.select(input);
        String outcome = "unavailable";
        try {
            var result = selector.select(input);
            var evidence = result == null ? null : result.evidence();
            if (evidence == null || !evidence.configuration().equals(config)
                    || !evidence.quizRevisionId().equals(input.quizRevisionId())
                    || evidence.revisionSchemaVersion() != input.revisionSchemaVersion()
                    || !evidence.random().context().equals(input.context())
                    || evidence.random().candidateCount() != input.eligibleItems().size()
                    || !evidence.matchesAllocation(input.eligibleItems()))
                throw new QuestionSelectionException(QuestionSelectionException.Reason.INVALID_RESULT);
            outcome = "allocated";
            return result;
        } catch (QuestionSelectionException failure) {
            outcome = failure.reason().name().toLowerCase(Locale.ROOT);
            throw failure;
        } finally {
            var bucket = config.quotas().shares().get(0).bucket();
            String dimension = bucket.topicId() == null ? "difficulty"
                    : bucket.difficulty() == null ? "topic" : "topic_and_difficulty";
            try {
                metrics.counter("quizmaker.attempt.selection", "strategy", config.strategy().name(),
                        "version", Integer.toString(config.algorithmVersion()), "quota", dimension, "outcome", outcome)
                        .increment();
            } catch (RuntimeException ignored) { /* Allocation telemetry cannot change the start outcome. */ }
        }
    }
}
