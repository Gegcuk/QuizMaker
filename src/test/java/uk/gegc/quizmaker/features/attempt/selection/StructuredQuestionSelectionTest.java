package uk.gegc.quizmaker.features.attempt.selection;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPolicyResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPresetServiceImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.*;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.RandomQuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.CandidatePool;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.Constraints;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.Request;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.RevisionBinding;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.SectionQuota;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.SelectedItems;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.*;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.Source.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.Violation.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.selection.StructuredQuestionSelection.validate;

class StructuredQuestionSelectionTest {
    private static final Instant CREATED = Instant.parse("2026-12-01T08:00:00Z");
    private static final Duration DEFAULT_DURATION = Duration.ofMinutes(10);
    private static final Duration MAXIMUM_BREAK = Duration.ofMinutes(5);
    private static final UUID GRAMMAR = id(20);
    private static final UUID READING = id(21);
    private static final UUID CASE_FIRST = id(10);
    private static final UUID CASE_SECOND = id(11);
    private static final UUID GRAMMAR_SINGLE = id(12);
    private static final UUID READING_FIRST = id(13);
    private static final UUID READING_SECOND = id(14);
    private static final UUID FOREIGN = id(99);

    private final AttemptPolicyResolver resolver = new AttemptPolicyResolverImpl(new AttemptPresetServiceImpl(),
            new SimpleMeterRegistry());
    private final QuizRevision revision = structured(id(1), 3);
    private final SectionPolicyResolution policy = policyFor(revision);

    @Test
    void wholeAtomicCaseAndOneNonAtomicMemberSatisfyExplicitQuotasWithRealResolvedPrecedence() {
        var selected = List.of(CASE_FIRST, CASE_SECOND, READING_FIRST);
        var quotas = List.of(new SectionQuota(GRAMMAR, 2, 2), new SectionQuota(READING, 1, 1));

        assertThat(policy.sections().get(1).provenance())
                .isEqualTo(new Provenance(SECTION_OVERRIDE, SECTION_OVERRIDE, SECTION_OVERRIDE));
        assertThat(policy.sections().get(1).maximumBreakBeforeSection()).isEqualTo(Duration.ofMinutes(2));
        assertThat(validate(request(selected, quotas, List.of(GRAMMAR_SINGLE))).valid()).isTrue();
    }

    @Test
    void exactQuotaDoesNotPermitReplacingOneAtomicCaseMemberWithAStandaloneQuestion() {
        var quotas = List.of(new SectionQuota(GRAMMAR, 2, 2));

        assertThat(validate(request(List.of(CASE_SECOND, GRAMMAR_SINGLE), quotas, List.of())).violations())
                .containsExactly(SPLIT_ATOMIC_CASE);
        assertThat(validate(request(List.of(CASE_FIRST, CASE_SECOND), quotas, List.of())).valid()).isTrue();
        assertThat(validate(request(List.of(GRAMMAR_SINGLE), List.of(new SectionQuota(GRAMMAR, 1, 2)),
                List.of())).valid()).isTrue();
    }

    @Test
    void unavailableCaseMemberIsNeverInventedAndTheApplicableQuotaStillFails() {
        var eligible = candidates(revision).stream().filter(item -> !item.id().equals(CASE_SECOND)).toList();
        var selection = List.of(CASE_FIRST);
        var request = boundRequest(revision, policy, eligible, selection, List.of(new SectionQuota(GRAMMAR, 4, 4)),
                List.of());

        assertThat(validate(request).violations()).containsExactly(SECTION_QUOTA_UNDERFLOW, SPLIT_ATOMIC_CASE);
        assertThat(validate(boundRequest(revision, policy, eligible, List.of(CASE_FIRST, CASE_SECOND),
                List.of(), List.of())).violations()).containsExactly(INELIGIBLE_ITEM);
        assertThat(request.selection().itemIds()).containsExactly(CASE_FIRST);
    }

    @Test
    void reorderingInvalidInputsKeepsTheBoundedCategoriesAndLeavesCallerCollectionsIntact() {
        var eligible = new ArrayList<>(candidates(revision));
        eligible.add(eligible.get(0));
        eligible.add(new QuestionSelection.Item(FOREIGN, 5));
        var selected = new ArrayList<>(List.of(CASE_FIRST, CASE_FIRST, GRAMMAR_SINGLE, READING_FIRST, FOREIGN));
        var quotas = new ArrayList<>(List.of(new SectionQuota(GRAMMAR, 0, 1), new SectionQuota(READING, 0, 0),
                new SectionQuota(GRAMMAR, 3, 3)));
        var excluded = new ArrayList<>(List.of(GRAMMAR_SINGLE, FOREIGN));
        var initial = boundRequest(revision, policy, eligible, selected, quotas, excluded);
        var result = validate(initial);

        assertThat(result.violations()).containsExactly(INVALID_CANDIDATE, DUPLICATE_CANDIDATE, INELIGIBLE_ITEM,
                DUPLICATE_SELECTED_ITEM, INVALID_EXCLUSION, EXCLUDED_ITEM, INVALID_SECTION_QUOTA,
                SECTION_QUOTA_OVERFLOW, SPLIT_ATOMIC_CASE);
        assertThat(eligible).containsExactlyElementsOf(initial.candidates().items());
        assertThat(selected).containsExactlyElementsOf(initial.selection().itemIds());
        assertThat(quotas).containsExactlyElementsOf(initial.constraints().quotas());
        assertThat(excluded).containsExactlyElementsOf(initial.constraints().excludedItemIds());
        assertThatThrownBy(() -> result.violations().clear()).isInstanceOf(UnsupportedOperationException.class);

        Collections.reverse(eligible);
        Collections.reverse(selected);
        Collections.reverse(quotas);
        Collections.reverse(excluded);
        assertThat(validate(boundRequest(revision, policy, eligible, selected, quotas, excluded))).isEqualTo(result);
        assertThat(validate(initial)).isEqualTo(result);
        assertThat(request(List.of(CASE_FIRST), List.of(), List.of()).toString())
                .doesNotContain(CASE_FIRST.toString(), revision.title());
    }

    @Test
    void sectionPolicyCannotBeReusedForAnotherRevisionWithIdenticalSectionAndItemIds() {
        var other = structured(id(2), 3);
        var otherPolicy = policyFor(other);
        assertThat(other.sections()).isEqualTo(revision.sections());

        assertThat(validate(boundRequest(other, policy, candidates(other), List.of(CASE_FIRST, CASE_SECOND),
                List.of(), List.of())).violations()).containsExactly(POLICY_BINDING_MISMATCH);
        assertThat(validate(boundRequest(other, otherPolicy, candidates(other), List.of(CASE_FIRST, CASE_SECOND),
                List.of(), List.of())).valid()).isTrue();
    }

    @Test
    void rejectsStaleStructuredCandidatesSelectionAndQuotasEvenWhenMembershipAndPositionsMatch() {
        var updated = structured(id(2), 3);
        var updatedPolicy = policyFor(updated);
        var oldSource = RevisionBinding.from(revision);
        var updatedSource = RevisionBinding.from(updated);
        var oldCandidates = new CandidatePool(oldSource, candidates(revision));
        var updatedCandidates = new CandidatePool(updatedSource, candidates(updated));
        var oldSelection = new SelectedItems(oldSource, List.of(GRAMMAR_SINGLE));
        var updatedSelection = new SelectedItems(updatedSource, List.of(GRAMMAR_SINGLE));
        var oldConstraints = new Constraints(oldSource, List.of(new SectionQuota(GRAMMAR, 1, 1)), List.of());
        var updatedConstraints = new Constraints(updatedSource, List.of(new SectionQuota(GRAMMAR, 2, 2)), List.of());

        assertThat(updated.sections()).isEqualTo(revision.sections());
        assertThat(updatedCandidates.items()).isEqualTo(oldCandidates.items());
        assertThat(updated.items().get(2).question().id()).isNotEqualTo(revision.items().get(2).question().id());
        assertThat(validate(new Request(1, revision, policy, oldCandidates, oldSelection, oldConstraints)).valid()).isTrue();
        assertThat(validate(new Request(1, updated, updatedPolicy, updatedCandidates, updatedSelection, updatedConstraints))
                .violations()).containsExactly(SECTION_QUOTA_UNDERFLOW);
        assertThat(validate(new Request(1, updated, updatedPolicy, oldCandidates, updatedSelection, oldConstraints))
                .violations()).containsExactly(CANDIDATE_REVISION_MISMATCH, CONSTRAINT_REVISION_MISMATCH);
        assertThat(validate(new Request(1, updated, updatedPolicy, updatedCandidates, updatedSelection, oldConstraints))
                .violations()).containsExactly(CONSTRAINT_REVISION_MISMATCH);
        assertThat(validate(new Request(1, updated, updatedPolicy, updatedCandidates, oldSelection, updatedConstraints))
                .violations()).containsExactly(SELECTION_REVISION_MISMATCH);
        var twoQuestions = new SelectedItems(updatedSource, List.of(CASE_FIRST, CASE_SECOND));
        assertThat(validate(new Request(1, updated, updatedPolicy, updatedCandidates, twoQuestions, updatedConstraints))
                .valid()).isTrue();
    }

    @Test
    void rejectsActualFlatSelectionFromAnotherRevisionEvenWhenItsIdsAreEligibleInBoth() {
        var original = flat(structured(id(3), 3));
        var updated = flat(structured(id(4), 3));
        var originalPolicy = policyFor(original);
        var updatedPolicy = policyFor(updated);
        var configuration = QuestionSelection.Configuration.manualSet(List.of(GRAMMAR_SINGLE));
        var originalInput = QuestionSelection.Input.fromRevision(originalPolicy.global().base().content(), original,
                configuration, List.of());
        var updatedInput = QuestionSelection.Input.fromRevision(updatedPolicy.global().base().content(), updated,
                configuration, List.of());
        var selector = QuestionSelectionFixtures.legacyService();
        var originalSelection = SelectedItems.from(selector.select(originalInput));
        var updatedSelection = SelectedItems.from(selector.select(updatedInput));
        var updatedCandidates = CandidatePool.from(updatedInput);
        var constraints = new Constraints(RevisionBinding.from(updated), List.of(), List.of());

        assertThat(originalSelection.itemIds()).isEqualTo(updatedSelection.itemIds());
        assertThat(original.items().get(2).question().id()).isNotEqualTo(updated.items().get(2).question().id());
        assertThat(validate(new Request(1, updated, updatedPolicy, updatedCandidates, originalSelection, constraints))
                .violations()).containsExactly(SELECTION_REVISION_MISMATCH);
        assertThat(validate(new Request(1, updated, updatedPolicy, CandidatePool.from(originalInput), updatedSelection,
                constraints)).violations()).containsExactly(CANDIDATE_REVISION_MISMATCH);
        assertThat(validate(new Request(1, updated, updatedPolicy, updatedCandidates, updatedSelection, constraints))
                .valid()).isTrue();
    }

    @Test
    void policyMustBindEverySectionInAuthoredOrderAndKeepTheSameGlobalRevision() {
        var reversed = new ArrayList<>(policy.sections());
        Collections.reverse(reversed);
        var otherGlobal = policyFor(structured(id(2), 3)).global();

        assertThat(withPolicy(capturePolicy(policy.global(), reversed))).containsExactly(POLICY_BINDING_MISMATCH);
        assertThat(withPolicy(capturePolicy(policy.global(), List.of(policy.sections().get(0)))))
                .containsExactly(POLICY_BINDING_MISMATCH);
        assertThat(withPolicy(capturePolicy(otherGlobal, policy.sections()))).containsExactly(POLICY_BINDING_MISMATCH);
    }

    @Test
    void effectiveValuesThatContradictPrecedenceAreRejectedThroughTheSameBoundary() {
        var grammar = policy.sections().get(0);
        var reading = policy.sections().get(1);
        var mislabeled = new ResolvedSection(READING, reading.duration(), reading.maximumBreakBeforeSection(),
                reading.requireAllAnswersForSectionSubmission(), new Provenance(SECTION_OVERRIDE, SECTION_OVERRIDE, GLOBAL_POLICY));
        var exceedsCeiling = new ResolvedSection(READING, reading.duration(), MAXIMUM_BREAK.plusSeconds(1),
                reading.requireAllAnswersForSectionSubmission(), reading.provenance());
        var firstWithBreak = new ResolvedSection(GRAMMAR, grammar.duration(), MAXIMUM_BREAK,
                grammar.requireAllAnswersForSectionSubmission(), new Provenance(GLOBAL_POLICY, SECTION_OVERRIDE, GLOBAL_POLICY));
        var forbiddenTimers = new GlobalPolicy(policy.global().base(), false, DEFAULT_DURATION, MAXIMUM_BREAK,
                TimeoutScope.CLOSE_SECTION);

        assertThat(withPolicy(capturePolicy(policy.global(), List.of(grammar, mislabeled))))
                .containsExactly(POLICY_PRECEDENCE_CONFLICT);
        assertThat(withPolicy(capturePolicy(policy.global(), List.of(grammar, exceedsCeiling))))
                .containsExactly(POLICY_PRECEDENCE_CONFLICT);
        assertThat(withPolicy(capturePolicy(policy.global(), List.of(firstWithBreak, reading))))
                .containsExactly(POLICY_PRECEDENCE_CONFLICT);
        assertThat(withPolicy(capturePolicy(forbiddenTimers, policy.sections())))
                .containsExactly(POLICY_PRECEDENCE_CONFLICT);
        assertThat(withPolicy(policy)).isEmpty();
    }

    @Test
    void unknownValidationVersionAndUnsupportedRevisionFormatFailClosed() {
        var valid = request(List.of(), List.of(), List.of());
        assertThat(validate(new Request(2, revision, policy, valid.candidates(), valid.selection(), valid.constraints()))
                .violations()).containsExactly(UNSUPPORTED_VALIDATION_VERSION);

        var item = revision.items().get(0);
        var start = new ScenarioGraph.Node(id(71), 0, ScenarioGraph.NodeType.ITEM, item.id());
        var end = new ScenarioGraph.Node(id(72), 1, ScenarioGraph.NodeType.TERMINAL, null);
        var edge = new ScenarioGraph.Edge(id(73), start.id(), end.id(), 0, ScenarioGraph.EdgeType.DEFAULT, null, null);
        var graph = new ScenarioGraph(1, start.id(), List.of(start, end), List.of(edge));
        var scenario = new QuizRevision(id(70), revision.quizId(), revision.ownerId(), QuizRevision.SCENARIO_FORMAT,
                "Branching exam", null, CREATED, List.of(item), List.of(), List.of(), graph);
        assertThat(validate(boundRequest(scenario, policy, candidates(scenario), List.of(), List.of(), List.of()))
                .violations()).containsExactly(UNSUPPORTED_REVISION_FORMAT);
    }

    @Test
    void malformedConstraintMetadataAndCandidatePositionsFailClosed() {
        var incorrectPosition = List.of(new QuestionSelection.Item(GRAMMAR_SINGLE, 97));
        assertThat(validate(boundRequest(revision, policy, incorrectPosition, List.of(GRAMMAR_SINGLE),
                List.of(new SectionQuota(GRAMMAR, 2, 1), new SectionQuota(FOREIGN, 0, 1)),
                List.of(FOREIGN))).violations())
                .containsExactly(INVALID_CANDIDATE, INELIGIBLE_ITEM, INVALID_EXCLUSION, INVALID_SECTION_QUOTA);
        assertThat(validate(null).violations()).containsExactly(INVALID_INPUT);
    }

    @Test
    void sectionOnlyRevisionUsesItsOwnQuotasWithoutInferringCaseMembership() {
        var sectioned = structured(id(2), 2);
        var request = boundRequest(sectioned, policyFor(sectioned), candidates(sectioned), List.of(CASE_FIRST),
                List.of(new SectionQuota(GRAMMAR, 1, 1)), List.of());

        assertThat(validate(request).valid()).isTrue();
    }

    @Test
    void implicitFlatAcceptsUnchangedAllAndRandomResultsFromTheRealSelectors() {
        var flat = flat(revision);
        var flatPolicy = policyFor(flat);
        var allInput = QuestionSelection.Input.fromRevision(flatPolicy.global().base().content(), flat,
                QuestionSelection.Configuration.all(), List.of());
        var randomInput = QuestionSelection.Input.fromRevision(flatPolicy.global().base().content(), flat,
                QuestionSelection.Configuration.randomCount(2), List.of(), new QuestionSelection.SelectionContext(1, id(90)));
        var all = QuestionSelectionFixtures.legacyService().select(allInput);
        var random = RandomQuestionSelection.select(randomInput, new QuestionSelection.SeedMaterial(1, new byte[32]));

        var constraints = new Constraints(RevisionBinding.from(flat), List.of(), List.of());
        assertThat(validate(new Request(1, flat, flatPolicy, CandidatePool.from(allInput), SelectedItems.from(all),
                constraints)).valid()).isTrue();
        assertThat(validate(new Request(1, flat, flatPolicy, CandidatePool.from(randomInput), SelectedItems.from(random),
                constraints)).valid()).isTrue();
        assertThat(all.itemIds()).containsExactly(CASE_FIRST, CASE_SECOND, GRAMMAR_SINGLE, READING_FIRST, READING_SECOND);
        assertThat(RandomQuestionSelection.select(randomInput, new QuestionSelection.SeedMaterial(1, new byte[32])))
                .isEqualTo(random);
    }

    private Request request(List<UUID> selected, List<SectionQuota> quotas, List<UUID> excluded) {
        return boundRequest(revision, policy, candidates(revision), selected, quotas, excluded);
    }

    private List<StructuredQuestionSelection.Violation> withPolicy(SectionPolicyResolution evidence) {
        return validate(boundRequest(revision, evidence, candidates(revision), List.of(CASE_FIRST, CASE_SECOND),
                List.of(), List.of())).violations();
    }

    private SectionPolicyResolution capturePolicy(GlobalPolicy global, List<ResolvedSection> sections) {
        return SectionPolicyResolution.capture(revision.id(), revision.schemaVersion(), global, sections);
    }

    private static Request boundRequest(QuizRevision target, SectionPolicyResolution policy,
                                        List<QuestionSelection.Item> eligible, List<UUID> selected,
                                        List<SectionQuota> quotas, List<UUID> excluded) {
        var source = RevisionBinding.from(target);
        return new Request(1, target, policy, new CandidatePool(source, eligible), new SelectedItems(source, selected),
                new Constraints(source, quotas, excluded));
    }

    private SectionPolicyResolution policyFor(QuizRevision target) {
        var preset = BuiltInPracticePreset.REFERENCE;
        var base = target.flat() ? BuiltInPracticePreset.V1.bindContent(new ContentPolicy(target.id(), target.schemaVersion(),
                FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED))
                : resolver.resolveSectionBase(target, preset, List.of());
        var global = new GlobalPolicy(base, true, DEFAULT_DURATION, MAXIMUM_BREAK, TimeoutScope.CLOSE_SECTION);
        var overrides = target.flat() ? List.<SectionOverride>of()
                : List.of(new SectionOverride(READING, Duration.ofMinutes(8), new LimitBreak(Duration.ofMinutes(2)), true));
        return resolver.resolveSections(new SectionPolicyResolution.Request(1, target, target.id(), global, overrides));
    }

    private static List<QuestionSelection.Item> candidates(QuizRevision target) {
        return target.items().stream().map(item -> new QuestionSelection.Item(item.id(), item.authoredPosition())).toList();
    }

    private static QuizRevision structured(UUID revisionId, int format) {
        var question = new QuestionRevision(id(100 + revisionId.getLeastSignificantBits()), id(52), 1,
                QuestionType.MCQ_SINGLE, Difficulty.EASY,
                "Which option describes an action?", "{\"options\":[{\"id\":\"a\",\"text\":\"run\",\"correct\":true},"
                + "{\"id\":\"b\",\"text\":\"blue\",\"correct\":false}]}", null, null, null, null, CREATED,
                List.of(new QuestionRevision.Option(id(53), "a", 0), new QuestionRevision.Option(id(54), "b", 1)));
        var items = List.of(new QuizRevision.Item(CASE_FIRST, 0, question), new QuizRevision.Item(CASE_SECOND, 1, question),
                new QuizRevision.Item(GRAMMAR_SINGLE, 2, question), new QuizRevision.Item(READING_FIRST, 3, question),
                new QuizRevision.Item(READING_SECOND, 4, question));
        var sections = List.of(new RevisionSection(READING, 1, 1, "Reading", null, List.of(READING_FIRST, READING_SECOND)),
                new RevisionSection(GRAMMAR, 1, 0, "Grammar", null, List.of(CASE_FIRST, CASE_SECOND, GRAMMAR_SINGLE)));
        var cases = format == 3 ? List.of(
                new RevisionCaseBlock(id(60), 1, GRAMMAR, 0, id(61), true, List.of(CASE_SECOND, CASE_FIRST)),
                new RevisionCaseBlock(id(62), 1, READING, 0, id(63), false, List.of(READING_FIRST, READING_SECOND)))
                : List.<RevisionCaseBlock>of();
        return new QuizRevision(revisionId, id(50), id(55), format, "Language exam", null, CREATED, items, sections, cases);
    }

    private static QuizRevision flat(QuizRevision source) {
        return new QuizRevision(source.id(), source.quizId(), source.ownerId(), 1, source.title(), null, CREATED,
                source.items());
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }
}
