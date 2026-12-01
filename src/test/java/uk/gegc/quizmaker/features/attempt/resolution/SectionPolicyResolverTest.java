package uk.gegc.quizmaker.features.attempt.resolution;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPolicyResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPresetServiceImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.*;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionStructure;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.Source.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.*;

class SectionPolicyResolverTest {
    private static final Instant CREATED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant OUTER_DEADLINE = CREATED.plusSeconds(2_400);
    private static final Duration FIVE_MINUTES = Duration.ofMinutes(5);
    private static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    private static final Duration FIFTEEN_MINUTES = Duration.ofMinutes(15);

    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AttemptPolicyResolver resolver = new AttemptPolicyResolverImpl(new AttemptPresetServiceImpl(), metrics);
    private final QuizRevision revision = revision(id(1));

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void appliesAllApprovedOverridesAndPreservesGlobalTimingCaseMembershipAndAttemptCompleteness(boolean requireAll) {
        var global = global(requireAll, FIVE_MINUTES, CLOSE_SECTION);
        var caseBlock = revision.caseBlocks().get(0);
        var vocabulary = revision.sections().get(1);
        assertThat(caseBlock.atomic()).isTrue();
        assertThat(caseBlock.sectionId()).isEqualTo(vocabulary.id());
        assertThat(caseBlock.itemIds()).containsExactly(vocabulary.itemIds().get(1), vocabulary.itemIds().get(0));

        var result = resolve(global, new SectionOverride(vocabulary.id(), TEN_MINUTES, new DisableBreak(), !requireAll));

        assertThat(result.global()).isEqualTo(global);
        assertThat(result.global().overallTiming()).isEqualTo(
                new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), OUTER_DEADLINE));
        assertThat(result.global().timeoutScope()).isEqualTo(CLOSE_SECTION);
        assertThat(result.global().requireAllAnswers()).isEqualTo(requireAll);
        assertThat(result.sections()).containsExactly(
                new ResolvedSection(section(0), FIFTEEN_MINUTES, null, requireAll,
                        new Provenance(GLOBAL_POLICY, NOT_APPLICABLE, GLOBAL_POLICY)),
                new ResolvedSection(section(1), TEN_MINUTES, null, !requireAll,
                        new Provenance(SECTION_OVERRIDE, SECTION_OVERRIDE, SECTION_OVERRIDE)),
                new ResolvedSection(section(2), FIFTEEN_MINUTES, FIVE_MINUTES, requireAll,
                        new Provenance(GLOBAL_POLICY, GLOBAL_POLICY, GLOBAL_POLICY)));
        assertThat(result.revisionId()).isEqualTo(revision.id());
        assertThat(result.revisionVersion()).isEqualTo(3);
        assertThat(revision.caseBlocks()).containsExactly(caseBlock);
    }

    @Test
    void preservesTheWholeAttemptTimeoutRuleEvenWithSectionOverrides() {
        var global = global(false, FIVE_MINUTES, END_ATTEMPT);
        var result = resolve(global, new SectionOverride(section(1), TEN_MINUTES, null, true));
        assertThat(result.global().timeoutScope()).isEqualTo(END_ATTEMPT);
        assertThat(result.sections().get(1).duration()).isEqualTo(TEN_MINUTES);
        assertThat(result.sections().get(1).requireAllAnswersForSectionSubmission()).isTrue();
    }

    @Test
    void inheritsSettingsForSectionedRevisionsAndKeepsFlatResolutionIntact() {
        var flatPolicy = resolver.resolve(PolicyResolutionFixtures.request());
        var global = new GlobalPolicy(flatPolicy.policy().timing(), false, null, null, CLOSE_SECTION,
                flatPolicy.policy().submission().requireAllAnswers());
        var sectionOnly = new QuizRevision(id(2), revision.quizId(), revision.ownerId(), 2, revision.title(), null,
                CREATED, revision.items(), revision.sections());
        var inherited = resolver.resolveSections(new Request(1, sectionOnly, sectionOnly.id(), global, List.of()));
        assertThat(inherited.sections()).extracting(ResolvedSection::sectionId)
                .containsExactly(section(0), section(1), section(2));
        assertThat(inherited.sections()).allSatisfy(section -> {
            assertThat(section.duration()).isNull();
            assertThat(section.maximumBreakBeforeSection()).isNull();
            assertThat(section.requireAllAnswersForSectionSubmission()).isFalse();
            assertThat(section.provenance()).isEqualTo(new Provenance(GLOBAL_POLICY, NOT_APPLICABLE, GLOBAL_POLICY));
        });

        var flat = new QuizRevision(flatPolicy.policy().content().quizRevisionId(), revision.quizId(), revision.ownerId(),
                1, revision.title(), null, CREATED, revision.items());
        var implicitId = RevisionStructure.from(flat).sections().get(0).id();
        var result = resolver.resolveSections(new Request(1, flat, flat.id(), global, List.of()));
        assertThat(result.global()).isEqualTo(global);
        assertThat(result.sections()).isEmpty();
        assertThat(resolver.resolve(PolicyResolutionFixtures.request())).isEqualTo(flatPolicy);
        rejected(new Request(1, flat, flat.id(), global, List.of(completeness(implicitId, true))), FORBIDDEN_OVERRIDE);
    }

    @Test
    void enforcesTheGlobalBreakCeilingAndGlobalProhibition() {
        var withBreak = global(false, FIVE_MINUTES, CLOSE_SECTION);
        var shorter = Duration.ofMinutes(2);
        assertThat(resolve(withBreak, limitBreak(section(1), shorter)).sections().get(1).maximumBreakBeforeSection())
                .isEqualTo(shorter);
        assertThat(resolve(withBreak, limitBreak(section(1), FIVE_MINUTES)).sections().get(1).maximumBreakBeforeSection())
                .isEqualTo(FIVE_MINUTES);
        rejected(request(withBreak, limitBreak(section(1), FIVE_MINUTES.plusNanos(1_000))), FORBIDDEN_OVERRIDE);
        rejected(request(withBreak, limitBreak(section(0), shorter)), FORBIDDEN_OVERRIDE);

        var noBreak = global(false, null, CLOSE_SECTION);
        assertThat(resolve(noBreak).sections().get(1).maximumBreakBeforeSection()).isNull();
        rejected(request(noBreak, limitBreak(section(1), shorter)), FORBIDDEN_OVERRIDE);
    }

    @Test
    void requiresSectionTimerAuthorityAndKeepsUntimedTransitionsFreeOfTimedBreaks() {
        var overallUntimed = resolver.resolve(PolicyResolutionFixtures.request()).policy().timing();
        var mixed = new GlobalPolicy(overallUntimed, true, null, FIVE_MINUTES, CLOSE_SECTION, false);
        var result = resolve(mixed, new SectionOverride(section(1), TEN_MINUTES, null, null));
        assertThat(result.global().overallTiming()).isEqualTo(overallUntimed);
        assertThat(result.sections().get(0).duration()).isNull();
        assertThat(result.sections().get(1).maximumBreakBeforeSection()).isEqualTo(FIVE_MINUTES);
        assertThat(result.sections().get(2).maximumBreakBeforeSection()).isNull();
        rejected(request(mixed, limitBreak(section(2), Duration.ofMinutes(1))), FORBIDDEN_OVERRIDE);

        var noSectionTimer = new GlobalPolicy(global(false, null, CLOSE_SECTION).overallTiming(), false,
                null, null, CLOSE_SECTION, false);
        rejected(request(noSectionTimer, new SectionOverride(section(1), TEN_MINUTES, null, null)), FORBIDDEN_OVERRIDE);
        assertThat(resolve(noSectionTimer, completeness(section(1), true)).sections().get(1)
                .requireAllAnswersForSectionSubmission()).isTrue();
    }

    @Test
    void validatesDurationsAndAcceptsMicrosecondBoundaries() {
        var global = global(false, FIVE_MINUTES, CLOSE_SECTION);
        for (var invalid : List.of(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofNanos(1))) {
            rejected(request(global, new SectionOverride(section(1), invalid, null, null)), INVALID_SECTION_DURATION);
            rejected(request(global, limitBreak(section(1), invalid)), INVALID_BREAK_DURATION);
        }
        rejected(request(global, limitBreak(section(1), null)), INVALID_BREAK_DURATION);
        var minimum = Duration.ofNanos(1_000);
        var result = resolve(global, new SectionOverride(section(1), minimum, new LimitBreak(minimum), null));
        assertThat(result.sections().get(1).duration()).isEqualTo(minimum);
        assertThat(result.sections().get(1).maximumBreakBeforeSection()).isEqualTo(minimum);
        var contradictory = new GlobalPolicy(global.overallTiming(), false, null, FIVE_MINUTES, CLOSE_SECTION, false);
        rejected(request(contradictory), INVALID_INPUT);
    }

    @Test
    void rejectsForeignRevisionDuplicateSectionCaseAndItemTargetsWithBoundedReasons() {
        var global = global(false, FIVE_MINUTES, CLOSE_SECTION);
        var override = completeness(section(1), true);
        var otherRevision = revision(id(100));
        assertThat(otherRevision.sections()).isEqualTo(revision.sections());
        rejected(new Request(1, otherRevision, revision.id(), global, List.of(override)), SECTION_REVISION_MISMATCH);
        rejected(request(global, override, override), DUPLICATE_SECTION_OVERRIDE);
        rejected(request(global, completeness(id(999), true)), UNKNOWN_SECTION);
        rejected(request(global, completeness(revision.caseBlocks().get(0).id(), true)), UNKNOWN_SECTION);
        rejected(request(global, completeness(revision.caseBlocks().get(0).itemIds().get(0), true)), UNKNOWN_SECTION);
        rejected(new Request(2, revision, revision.id(), global, List.of(override)), UNSUPPORTED_SECTION_POLICY_VERSION);
        assertThat(resolve(global, override).sections().get(1).requireAllAnswersForSectionSubmission()).isTrue();
        assertThat(metrics.get("attempt.section.policy.resolutions").tag("version", "1")
                .tag("outcome", "failure").tag("reason", "SECTION_REVISION_MISMATCH").counter().count()).isEqualTo(1);
        assertThat(metrics.get("attempt.section.policy.resolutions").tag("version", "1")
                .tag("outcome", "success").tag("reason", "none").counter().count()).isEqualTo(1);
    }

    @Test
    void doesNotInterpretAScenarioRevisionAsImplicitFlat() {
        var item = revision.items().get(0);
        var entry = new ScenarioGraph.Node(id(71), 0, ScenarioGraph.NodeType.ITEM, item.id());
        var end = new ScenarioGraph.Node(id(72), 1, ScenarioGraph.NodeType.TERMINAL, null);
        var edge = new ScenarioGraph.Edge(id(73), entry.id(), end.id(), 0, ScenarioGraph.EdgeType.DEFAULT, null, null);
        var graph = new ScenarioGraph(1, entry.id(), List.of(entry, end), List.of(edge));
        var scenario = new QuizRevision(id(70), revision.quizId(), revision.ownerId(), QuizRevision.SCENARIO_FORMAT,
                "Branching exam", null, CREATED, List.of(item), List.of(), List.of(), graph);
        rejected(new Request(1, scenario, scenario.id(), global(false, FIVE_MINUTES, CLOSE_SECTION), List.of()),
                UNSUPPORTED_SECTION_STRUCTURE);
    }

    @Test
    void hashesCanonicalEvidenceByRevisionPolicyAndProvenanceInAuthoredOrder() {
        var global = global(false, FIVE_MINUTES, CLOSE_SECTION);
        var a = completeness(section(0), true);
        var b = limitBreak(section(1), Duration.ofMinutes(2));
        var mutable = new ArrayList<>(List.of(b, a));
        var captured = new Request(1, revision, revision.id(), global, mutable);
        mutable.clear();
        var result = resolver.resolveSections(captured);
        assertThat(result).isEqualTo(resolve(global, a, b));
        assertThat(result.sections()).extracting(ResolvedSection::sectionId)
                .containsExactly(section(0), section(1), section(2));
        var otherRevision = revision(id(100));
        assertThat(result.hash()).isEqualTo("7b3184635fb6f72e59f415a6ee72c4926dd98adb226a3690a6ab79b92be5d6c4")
                .isNotEqualTo(
                resolver.resolveSections(new Request(1, otherRevision, otherRevision.id(), global, List.of(a, b))).hash());
        assertThat(result.hash()).isNotEqualTo(resolve(global, a, limitBreak(section(1), Duration.ofMinutes(3))).hash());
        var laterDeadline = new GlobalPolicy(
                new TimingPolicy(TimingMode.TOTAL_ATTEMPT, global.overallTiming().duration(), OUTER_DEADLINE.plusSeconds(1)),
                true, FIFTEEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION, false);
        assertThat(result.hash()).isNotEqualTo(resolve(laterDeadline, a, b).hash());
        var inherited = resolve(global);
        var explicit = resolve(global, completeness(section(0), false));
        assertThat(inherited.sections().get(0).requireAllAnswersForSectionSubmission()).isFalse();
        assertThat(explicit.sections().get(0).requireAllAnswersForSectionSubmission()).isFalse();
        assertThat(inherited.hash()).isNotEqualTo(explicit.hash());
    }

    private GlobalPolicy global(boolean requireAll, Duration maximumBreak, TimeoutScope scope) {
        var timing = new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), OUTER_DEADLINE);
        var allowed = new AllowedChoices(Set.of(), Set.of(), Set.of(true), Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(timing), Set.of(true));
        var choices = new ArrayList<Choice>();
        choices.add(new TimingChoice(timing));
        if (requireAll) {
            choices.add(new DraftsChoice(true));
            choices.add(new EditableResponsesChoice(true));
        }
        var policy = resolver.resolve(PolicyResolutionFixtures.request(
                new SourceOverrides(OverrideSource.AUTHOR, 1, allowed, choices))).policy();
        return new GlobalPolicy(policy.timing(), true, FIFTEEN_MINUTES, maximumBreak, scope,
                policy.submission().requireAllAnswers());
    }

    private SectionPolicyResolution resolve(GlobalPolicy global, SectionOverride... overrides) {
        return resolver.resolveSections(request(global, overrides));
    }

    private Request request(GlobalPolicy global, SectionOverride... overrides) {
        return new Request(1, revision, revision.id(), global, List.of(overrides));
    }

    private void rejected(Request request, Reason reason) {
        assertThatThrownBy(() -> resolver.resolveSections(request))
                .isInstanceOfSatisfying(PolicyResolutionException.class, failure -> {
                    assertThat(failure.reason()).isEqualTo(reason);
                    assertThat(failure).hasNoCause().hasMessage("Attempt policy resolution rejected: " + reason);
                });
    }

    private static SectionOverride limitBreak(UUID sectionId, Duration duration) {
        return new SectionOverride(sectionId, null, new LimitBreak(duration), null);
    }

    private static SectionOverride completeness(UUID sectionId, boolean requireAll) {
        return new SectionOverride(sectionId, null, null, requireAll);
    }

    private static QuizRevision revision(UUID revisionId) {
        var question = new QuestionRevision(id(51), id(52), 1, QuestionType.MCQ_SINGLE, Difficulty.EASY,
                "Which option describes an action?", "{\"options\":[{\"id\":\"a\",\"text\":\"run\",\"correct\":true},"
                + "{\"id\":\"b\",\"text\":\"blue\",\"correct\":false}]}", null, null, null, null, CREATED,
                List.of(new QuestionRevision.Option(id(53), "a", 0), new QuestionRevision.Option(id(54), "b", 1)));
        var items = List.of(new QuizRevision.Item(id(10), 0, question), new QuizRevision.Item(id(11), 1, question),
                new QuizRevision.Item(id(12), 2, question), new QuizRevision.Item(id(13), 3, question));
        var sections = List.of(
                new RevisionSection(section(2), 1, 9, "Reading", null, List.of(id(13))),
                new RevisionSection(section(0), 1, 0, "Grammar", null, List.of(id(10))),
                new RevisionSection(section(1), 1, 4, "Vocabulary", null, List.of(id(11), id(12))));
        var blocks = List.of(new RevisionCaseBlock(id(60), 1, section(1), 3, id(61), true, List.of(id(12), id(11))));
        return new QuizRevision(revisionId, id(50), id(55), 3, "Language exam", null, CREATED, items, sections, blocks);
    }

    private static UUID section(int position) {
        return id(20 + position);
    }

    private static UUID id(long value) {
        return new UUID(0, value);
    }
}
