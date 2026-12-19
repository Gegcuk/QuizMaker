package uk.gegc.quizmaker.features.attempt.application.impl;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.AttemptPresetService;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValidationException;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.FormalAssignmentPreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.AssignedScenarioPreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution.ValueSource;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;

import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;

@Service
public final class AttemptPolicyResolverImpl implements AttemptPolicyResolver {
    private final AttemptPresetService presets;
    private final MeterRegistry metrics;
    private final CanonicalPolicyFormat format = new CanonicalPolicyFormat();

    public AttemptPolicyResolverImpl(AttemptPresetService presets, MeterRegistry metrics) {
        this.presets = Objects.requireNonNull(presets);
        this.metrics = Objects.requireNonNull(metrics);
    }

    @Override
    public PolicyResolution resolveFormalAssignment(ContentPolicy content, AttemptLimitPolicy attempts, Instant closesAt) {
        return format.encodeFormalAssignment(FormalAssignmentPreset.bind(content, attempts, closesAt));
    }

    @Override
    public PolicyResolution resolveAssignedScenario(ContentPolicy content, AttemptLimitPolicy attempts,
            Instant closesAt, boolean requireAllAnswers) {
        return format.encodeAssignedScenario(AssignedScenarioPreset.bind(content, attempts, closesAt, requireAllAnswers));
    }

    @Override
    public ResolvedAttemptPolicy resolveSectionBase(QuizRevision revision, PresetReference preset,
                                                    List<SourceOverrides> overrides) {
        try {
            check(revision != null, INVALID_INPUT);
            check(revision.structured(), UNSUPPORTED_SECTION_STRUCTURE);
            var caseMode = revision.schemaVersion() == 3 ? CaseMode.REVISION_BOUND : CaseMode.NOT_CONFIGURED;
            var content = new ContentPolicy(revision.id(), revision.schemaVersion(), FormMode.PRECOMPUTED,
                    SectionMode.EXPLICIT, caseMode);
            return compose(new PolicyResolutionRequest(RESOLVER_VERSION, CANONICAL_VERSION, HASH_ALGORITHM,
                    preset, content, overrides)).policy();
        } catch (PolicyResolutionException failure) {
            countSectionResolution("failure", failure.reason().name());
            throw failure;
        } catch (PolicyValidationException failure) {
            countSectionResolution("failure", failure.reason().name());
            throw failure;
        } catch (PresetResolutionException failure) {
            countSectionResolution("failure", failure.reason().name());
            throw failure;
        }
    }

    @Override
    public PolicyResolution resolve(PolicyResolutionRequest request) {
        try {
            var result = resolveValue(request);
            count("success", "none");
            countSources(result);
            return result;
        } catch (PolicyResolutionException ex) {
            count("failure", ex.reason().name());
            throw ex;
        } catch (PolicyValidationException ex) {
            count("failure", ex.reason().name());
            throw ex;
        } catch (PresetResolutionException ex) {
            count("failure", ex.reason().name());
            throw ex;
        }
    }

    @Override
    public SectionPolicyResolution resolveSections(SectionPolicyResolution.Request request) {
        try {
            var result = SectionPolicyResolver.resolve(request);
            countSectionResolution("success", "none");
            return result;
        } catch (PolicyResolutionException failure) {
            countSectionResolution("failure", failure.reason().name());
            throw failure;
        }
    }

    private void countSectionResolution(String outcome, String reason) {
        try {
            metrics.counter("attempt.section.policy.resolutions", "version", Integer.toString(SectionPolicyResolution.VERSION),
                    "outcome", outcome, "reason", reason).increment();
        } catch (RuntimeException ignored) {
            // Telemetry cannot affect resolution or its rejection reason.
        }
    }

    private PolicyResolution resolveValue(PolicyResolutionRequest request) {
        check(request != null, INVALID_INPUT);
        check(request.content().sections() == SectionMode.IMPLICIT_FLAT, UNSUPPORTED_SECTION_STRUCTURE);
        var composed = compose(request);
        return format.encode(request.preset(), composed.policy(), composed.provenance());
    }

    private ComposedPolicy compose(PolicyResolutionRequest request) {
        check(request.resolverVersion() == RESOLVER_VERSION, UNSUPPORTED_RESOLVER_VERSION);
        check(request.canonicalVersion() == CANONICAL_VERSION, UNSUPPORTED_CANONICAL_VERSION);
        check(HASH_ALGORITHM.equals(request.hashAlgorithm()), UNSUPPORTED_HASH_ALGORITHM);
        var base = presets.load(request.preset()).bindContent(request.content());
        var sources = new EnumMap<OverrideSource, SourceOverrides>(OverrideSource.class);
        for (var source : request.overrides()) {
            check(source.sourceVersion() == 1, UNSUPPORTED_SOURCE_VERSION);
            check(sources.putIfAbsent(source.source(), source) == null, DUPLICATE_SOURCE);
        }

        var answerOrder = base.answerOrdering();
        var hints = base.hints();
        var submission = base.submission();
        EditableResponsesChoice editableResponses = null;
        var navigation = base.navigation();
        var delivery = base.delivery();
        var selection = base.questionSelection();
        var attempts = base.attempts();
        var timing = base.timing();
        var provenance = new HashMap<String, ValueSource>();
        // Explicit precedence, independent of input collection order. Safety/structural facts
        // cannot be overridden because Choice has no representation for those fields.
        for (var sourceType : List.of(OverrideSource.AUTHOR, OverrideSource.PARTICIPANT)) {
            var source = sources.get(sourceType);
            if (source == null) continue;
            var seen = new HashSet<Setting>();
            for (var choice : source.choices()) {
                check(seen.add(choice.setting()), DUPLICATE_SETTING);
                var origin = new ValueSource(sourceType == OverrideSource.AUTHOR
                        ? PolicyResolution.Source.AUTHOR : PolicyResolution.Source.PARTICIPANT, 1);
                if (choice instanceof AnswerOrderChoice order) {
                    check(source.allowed().answerOrders().contains(order.value()), FORBIDDEN_OVERRIDE);
                    answerOrder = new AnswerOrderingPolicy(order.value(), base.answerOrdering().algorithmVersion());
                    provenance.put("answerOrdering.mode", origin);
                } else if (choice instanceof HintChoice hint) {
                    check(source.allowed().hintModes().contains(hint.value()), FORBIDDEN_OVERRIDE);
                    hints = new HintPolicy(hint.value(), base.hints().source());
                    provenance.put("hints.mode", origin);
                } else if (choice instanceof NavigationChoice selected) {
                    check(sourceType == OverrideSource.AUTHOR && source.allowed().navigation().contains(selected.value()), FORBIDDEN_OVERRIDE);
                    navigation = selected.value();
                    provenance.put("navigation.mode", origin);
                    if (navigation.rules() != null) for (String field : List.of("version", "allowSkipAndReturn", "allowAcceptedRevisit"))
                        provenance.put("navigation.rules." + field, origin);
                } else if (choice instanceof DeliveryChoice selected) {
                    check(sourceType == OverrideSource.AUTHOR && source.allowed().delivery().contains(selected.value()), FORBIDDEN_OVERRIDE);
                    delivery = new DeliveryPolicy(selected.value());
                    provenance.put("delivery.mode", origin);
                } else if (choice instanceof SelectionChoice selected) {
                    check(sourceType == OverrideSource.AUTHOR && source.allowed().selection().contains(selected.value()), FORBIDDEN_OVERRIDE);
                    selection = selected.value();
                    provenance.put("questionSelection.mode", origin);
                    if (selection.count() != null) provenance.put("questionSelection.count", origin);
                    if (selection.percentageBasisPoints() != null) provenance.put("questionSelection.percentageBasisPoints", origin);
                    for (int i = 0; i < selection.manualItemIds().size(); i++)
                        provenance.put("questionSelection.manualItemIds[" + i + "]", origin);
                } else if (choice instanceof AttemptLimitChoice selected) {
                    check(sourceType == OverrideSource.AUTHOR && source.allowed().attemptLimits().contains(selected.value()), FORBIDDEN_OVERRIDE);
                    attempts = selected.value();
                    provenance.put("attempts.mode", origin);
                    if (attempts.maximumAttempts() != null) provenance.put("attempts.maximumAttempts", origin);
                    if (!attempts.cooldown().isZero()) {
                        provenance.put("attempts.cooldownSeconds", origin); provenance.put("attempts.cooldownNanos", origin);
                    }
                } else if (choice instanceof TimingChoice selected) {
                    check(sourceType == OverrideSource.AUTHOR && source.allowed().timing().contains(selected.value()), FORBIDDEN_OVERRIDE);
                    timing = selected.value();
                    provenance.put("timing.mode", origin);
                    if (timing.duration() != null) {
                        provenance.put("timing.durationSeconds", origin); provenance.put("timing.durationNanos", origin);
                    }
                    if (timing.overallDeadline() != null) {
                        provenance.put("timing.overallDeadlineSeconds", origin); provenance.put("timing.overallDeadlineNanos", origin);
                    }
                } else if (choice instanceof EditableResponsesChoice editable) {
                    check(sourceType == OverrideSource.AUTHOR
                            && source.allowed().editableResponses().contains(editable), FORBIDDEN_OVERRIDE);
                    editableResponses = editable;
                    provenance.put("answerChange.mode", origin);
                    provenance.put("submission.requireAllAnswers", origin);
                } else if (choice instanceof DraftsChoice draft) {
                    check(sourceType == OverrideSource.AUTHOR && source.allowed().drafts().contains(draft.enabled()), FORBIDDEN_OVERRIDE);
                    submission = new SubmissionPolicy(draft.enabled(), false, submission.requireAllAnswers(),
                            submission.completionConfirmationRequired(), submission.mode(), submission.retries(),
                            submission.finalSubmitPayload(), submission.unanswered());
                    provenance.put("submission.draftsEnabled", origin);
                }
            }
        }
        var answerChange = base.answerChange();
        var disclosure = base.disclosure();
        if (editableResponses != null) {
            answerChange = new AnswerChangePolicy(editableResponses.mode());
            submission = new SubmissionPolicy(submission.draftsEnabled(), false, editableResponses.requireAllAnswers(),
                    submission.completionConfirmationRequired(), submission.mode(), submission.retries(),
                    submission.finalSubmitPayload(), submission.unanswered());
            disclosure = new DisclosurePolicy(disclosure.rules().stream().map(rule -> rule.when() == ReleaseMoment.AFTER_ACCEPTANCE
                    ? new DisclosureRule(rule.category(), ReleaseMoment.AFTER_COMPLETION) : rule).toList());
        }
        // Re-enter the existing aggregate validator after composition; no parallel rule set.
        var effective = new ResolvedAttemptPolicy(base.schemaVersion(), base.content(), selection,
                base.questionOrdering(), answerOrder, delivery, navigation, submission,
                answerChange, disclosure, hints, timing, base.pause(), attempts,
                base.access(), base.grading(), base.review(), base.results(), base.accessibility(), base.integrity());
        return new ComposedPolicy(effective, provenance);
    }

    private record ComposedPolicy(ResolvedAttemptPolicy policy, Map<String, ValueSource> provenance) {}

    private static void check(boolean valid, PolicyResolutionException.Reason reason) {
        if (!valid) throw new PolicyResolutionException(reason);
    }

    private void count(String outcome, String reason) {
        try {
            metrics.counter("attempt.policy.resolutions", "resolver_version", "1", "outcome", outcome, "reason", reason).increment();
        } catch (RuntimeException ignored) {
            // Telemetry must not change a deterministic resolution or hide its original error.
        }
    }

    private void countSources(PolicyResolution result) {
        try {
            result.provenance().values().stream().distinct().forEach(source ->
                    metrics.counter("attempt.policy.resolution.sources", "source", source.source().name(),
                            "source_version", "1").increment());
        } catch (RuntimeException ignored) {
            // These labels come exclusively from the closed source vocabulary.
        }
    }
}
