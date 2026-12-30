package uk.gegc.quizmaker.features.attempt.application.impl;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.application.SectionProgressService;
import uk.gegc.quizmaker.features.attempt.application.QuestionSelectionService;
import uk.gegc.quizmaker.features.attempt.application.StructuredFormMaterializer;
import uk.gegc.quizmaker.features.attempt.config.SectionedStartProperties;
import uk.gegc.quizmaker.features.attempt.domain.model.form.FixedForm;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.DisclosureCategory;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.GradingMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.ReleaseMoment;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SelectionMode;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.*;
import uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException;
import uk.gegc.quizmaker.features.attempt.domain.repository.SectionExecutionPolicyRepository;
import uk.gegc.quizmaker.features.attempt.domain.repository.StructuredFormRepository;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionExecutionPolicyFormat;
import uk.gegc.quizmaker.features.quiz.application.QuizCaseContentReader;
import uk.gegc.quizmaker.features.quiz.application.QuizPracticeSourceService;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContent.ReadScope;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.CaseContentException;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

/** Prepares section-specific evidence within the canonical start transaction. */
@Component
@EnableConfigurationProperties(SectionedStartProperties.class)
public class SectionedAttemptStart {
    private final SectionedStartProperties launch;
    private final boolean participantFlowEnabled;
    private final SectionExecutionPolicyRepository policies;
    private final StructuredFormMaterializer materializer;
    private final StructuredFormRepository forms;
    private final SectionProgressService progress;
    private final QuizCaseContentReader caseContent;
    private final SectionExecutionPolicyFormat policyFormat = new SectionExecutionPolicyFormat();
    private final CanonicalPolicyFormat snapshotFormat = new CanonicalPolicyFormat();

    public SectionedAttemptStart(SectionedStartProperties launch, Environment environment,
            SectionExecutionPolicyRepository policies, StructuredFormMaterializer materializer,
            StructuredFormRepository forms, SectionProgressService progress, QuizCaseContentReader caseContent) {
        this.launch = launch;
        // Match @ConditionalOnProperty(havingValue = "true") on the participant controllers.
        this.participantFlowEnabled = List.of("quizmaker.attempts.section-commands-enabled",
                        "quizmaker.attempts.navigation-commands-enabled", "quizmaker.attempts.participant-view-enabled",
                        "quizmaker.attempts.response-acceptance-enabled", "quizmaker.attempts.submission-enabled",
                        "quizmaker.attempts.practice-flow-enabled", "quizmaker.attempt-expiry.enabled")
                .stream().allMatch(property -> "true".equalsIgnoreCase(environment.getProperty(property)));
        this.policies = policies;
        this.materializer = materializer;
        this.forms = forms;
        this.progress = progress;
        this.caseContent = caseContent;
    }

    boolean matches(UUID quizId, UUID requestedRevision) {
        return quizId.equals(launch.quizId()) && requestedRevision.equals(launch.structuredRevisionId());
    }

    void requireFreshPublication(QuizPracticeSourceService.Access access, long expectedVersion) {
        require(launch.enabled() && participantFlowEnabled, STARTS_PAUSED);
        require(access.publicationVersion() == expectedVersion && expectedVersion == launch.publicationVersion()
                && access.currentRevisionId().equals(launch.flatRevisionId()), STALE_PUBLICATION);
    }

    PolicyResolution resolve(QuizRevision revision) {
        require(revision.structured() && !revision.items().isEmpty(), UNSUPPORTED_CAPABILITY);
        var stored = policies.find(revision.id(), launch.sectionPolicyId())
                .orElseThrow(() -> new AttemptStartException(UNSUPPORTED_CAPABILITY));
        try {
            var published = policyFormat.decode(stored.version(), stored.canonical(), stored.hash());
            var resolution = published.resolution();
            require(revision.id().equals(resolution.revisionId()) && revision.schemaVersion() == resolution.revisionVersion()
                    && published.orderedSectionIds().equals(revision.sections().stream().map(section -> section.id()).toList()),
                    UNSUPPORTED_CAPABILITY);
            var policy = resolution.global().base();
            require((policy.questionSelection().mode() == SelectionMode.ALL
                    || policy.questionSelection().mode() == SelectionMode.STRATIFIED)
                    && policy.answerChange().mode() == AnswerChangeMode.LOCK_ON_ACCEPTANCE
                    && policy.grading().mode() == GradingMode.BINARY
                    && policy.disclosure().releaseOf(DisclosureCategory.TOTAL_SCORE) == ReleaseMoment.AFTER_COMPLETION,
                    UNSUPPORTED_CAPABILITY);
            return snapshotFormat.encodePublishedSection(policy);
        } catch (SectionExecutionPolicyException failure) {
            throw new AttemptStartException(failure.reason() == SectionExecutionPolicyException.Reason.UNSUPPORTED_VERSION
                    ? UNSUPPORTED_VERSION : UNSUPPORTED_CAPABILITY);
        }
    }

    void requireCaseContent(QuizRevision revision) {
        if (revision.caseBlocks().isEmpty()) return;
        var caseIds = revision.caseBlocks().stream().map(RevisionCaseBlock::id).collect(Collectors.toUnmodifiableSet());
        try {
            caseContent.requireAvailable(new ReadScope(revision.quizId(), revision.id(), revision.ownerId()), caseIds);
        } catch (CaseContentException failure) {
            throw new AttemptStartException(switch (failure.reason()) {
                case PERSISTENCE_UNAVAILABLE, UNKNOWN_OUTCOME -> PERSISTENCE_UNAVAILABLE;
                default -> MATERIAL_UNAVAILABLE;
            });
        }
    }

    FixedForm materialize(UUID ownerId, QuizRevision revision, ResolvedAttemptPolicy policy, UUID commandId,
                          QuestionSelectionService selector) {
        var binding = RevisionBinding.from(revision);
        var config = policy.questionSelection().configuration();
        var context = config.strategy().random() ? new QuestionSelection.SelectionContext(1, commandId) : null;
        var input = context == null ? null
                : QuestionSelection.Input.fromRevision(policy.content(), revision, config, List.of(), context);
        var chosen = input == null ? null : selector.select(input);
        var selectedIds = chosen == null ? null : Set.copyOf(chosen.itemIds());
        var items = new ArrayList<FixedForm.Item>();
        for (var section : revision.sections()) {
            for (var sourceItemId : section.itemIds()) {
                if (selectedIds == null || selectedIds.contains(sourceItemId))
                    items.add(new FixedForm.Item(UUID.randomUUID(), sourceItemId, items.size()));
            }
        }
        var form = new FixedForm(UUID.randomUUID(), 1, revision.id(), items);
        var candidates = input == null ? new CandidatePool(binding, revision.items().stream()
                .map(item -> new QuestionSelection.Item(item.id(), item.authoredPosition())).toList())
                : CandidatePool.from(input);
        var selected = new SelectedItems(binding, items.stream().map(FixedForm.Item::sourceItemId).toList());
        materializer.materialize(ownerId, new StructuredFormMaterializer.Command(form, launch.sectionPolicyId(),
                candidates, selected, new Constraints(binding, List.of(), List.of()),
                chosen == null ? null : chosen.evidence()));
        return form;
    }

    void initializeTiming(UUID attemptId) {
        progress.initializeTiming(attemptId);
    }

    StructuredFormRepository.ReplayMode replayMode(UUID ownerId, UUID attemptId, UUID formId) {
        return forms.replayMode(ownerId, attemptId, formId);
    }
}
