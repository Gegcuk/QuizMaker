package uk.gegc.quizmaker.features.attempt.resolution;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPolicyResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPresetServiceImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.command.AttemptCommands;
import uk.gegc.quizmaker.features.attempt.domain.model.lifecycle.AttemptLifecycle;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValidationException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.CaseMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.ContentPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.FormMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.SectionMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingMode;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.TimingPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetReference;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.PresetResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException.Reason;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.*;
import uk.gegc.quizmaker.features.attempt.domain.model.snapshot.PolicySnapshotException;
import uk.gegc.quizmaker.features.attempt.infra.policy.CanonicalPolicyFormat;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionStructure;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.ScenarioGraph;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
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
    private static final TimingPolicy OVERALL_TIMING =
            new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), OUTER_DEADLINE);
    private static final TimingPolicy NO_OVERALL_TIMER = new TimingPolicy(TimingMode.NONE);

    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final AttemptPolicyResolver resolver = new AttemptPolicyResolverImpl(new AttemptPresetServiceImpl(), metrics);
    private final QuizRevision revision = revision(id(1));

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void appliesAllApprovedOverridesAndPreservesGlobalTimingCaseMembershipAndAttemptCompleteness(boolean requireAll) {
        var timeoutScope = requireAll ? END_ATTEMPT : CLOSE_SECTION;
        var global = global(requireAll, FIVE_MINUTES, timeoutScope);
        var caseBlock = revision.caseBlocks().get(0);
        var vocabulary = revision.sections().get(1);
        assertThat(caseBlock.atomic()).isTrue();
        assertThat(caseBlock.sectionId()).isEqualTo(vocabulary.id());
        assertThat(caseBlock.itemIds()).containsExactly(vocabulary.itemIds().get(1), vocabulary.itemIds().get(0));

        var result = resolve(global, new SectionOverride(vocabulary.id(), TEN_MINUTES, new DisableBreak(), !requireAll));

        assertThat(result.global()).isEqualTo(global);
        assertThat(result.global().overallTiming()).isEqualTo(
                new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(30), OUTER_DEADLINE));
        assertThat(result.global().timeoutScope()).isEqualTo(timeoutScope);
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
    void rejectsAnEffectiveTimerThatCanCloseASectionBeforeAttemptFinalization() {
        var exam = twoSectionExam();
        var overall = new TimingPolicy(TimingMode.TOTAL_ATTEMPT, TEN_MINUTES, null);
        var base = baseFor(exam, overall, true, false);
        assertThat(base.answerChange().mode()).isEqualTo(AnswerChangeMode.EDIT_UNTIL_FINALIZATION);
        assertThat(base.submission().requireAllAnswers()).isFalse();

        var local = new GlobalPolicy(base, true, null, null, CLOSE_SECTION);
        for (var section : exam.sections()) {
            var timed = new SectionOverride(section.id(), FIVE_MINUTES, null, null);
            rejected(new Request(1, exam, exam.id(), local, List.of(timed)), INCOMPATIBLE_SECTION_FINALIZATION);
        }
        var inherited = new GlobalPolicy(base, true, FIVE_MINUTES, null, CLOSE_SECTION);
        rejected(new Request(1, exam, exam.id(), inherited, List.of()), INCOMPATIBLE_SECTION_FINALIZATION);
    }

    @ParameterizedTest
    @ValueSource(ints = {10, 15})
    void acceptsExplicitAndInheritedTimersWhenTheAttemptLimitWins(int sectionMinutes) {
        var exam = twoSectionExam();
        var overall = new TimingPolicy(TimingMode.TOTAL_ATTEMPT, TEN_MINUTES, null);
        var base = baseFor(exam, overall, true, false);
        var sectionDuration = Duration.ofMinutes(sectionMinutes);
        var local = new GlobalPolicy(base, true, null, null, CLOSE_SECTION);
        var timed = new SectionOverride(exam.sections().get(0).id(), sectionDuration, null, null);
        var explicit = resolver.resolveSections(new Request(1, exam, exam.id(), local, List.of(timed)));
        assertThat(explicit.global().overallTiming()).isEqualTo(overall);
        assertThat(explicit.sections().get(0).duration()).isEqualTo(sectionDuration);

        var inherited = new GlobalPolicy(base, true, sectionDuration, null, CLOSE_SECTION);
        var result = resolver.resolveSections(new Request(1, exam, exam.id(), inherited, List.of()));
        assertThat(result.global().overallTiming()).isEqualTo(overall);
        assertThat(result.sections()).extracting(ResolvedSection::duration)
                .containsExactly(sectionDuration, sectionDuration);
    }

    @Test
    void absoluteDeadlineAloneCannotGuaranteeAttemptExpiryBeforeASectionTimer() {
        var exam = twoSectionExam();
        var overall = new TimingPolicy(TimingMode.TOTAL_ATTEMPT, null, OUTER_DEADLINE);
        var base = baseFor(exam, overall, true, false);
        var global = new GlobalPolicy(base, true, FIFTEEN_MINUTES, null, CLOSE_SECTION);
        rejected(new Request(1, exam, exam.id(), global, List.of()), INCOMPATIBLE_SECTION_FINALIZATION);
    }

    @Test
    void keepsEditingUntilAttemptFinalizationForGroupingAndTerminalTimeouts() {
        var base = baseFor(revision, OVERALL_TIMING, true);
        var grouping = new GlobalPolicy(base, true, null, null, CLOSE_SECTION);
        var grouped = resolve(grouping);
        assertThat(grouped.global().base().answerChange().mode()).isEqualTo(AnswerChangeMode.EDIT_UNTIL_FINALIZATION);
        assertThat(grouped.global().overallTiming()).isEqualTo(OVERALL_TIMING);
        assertThat(grouped.sections()).allSatisfy(section -> assertThat(section.duration()).isNull());

        var endingAttempt = new GlobalPolicy(base, true, null, null, END_ATTEMPT);
        var timed = new SectionOverride(section(0), FIVE_MINUTES, null, null);
        assertThat(resolve(endingAttempt, timed).sections().get(0).duration()).isEqualTo(FIVE_MINUTES);

        var single = new QuizRevision(id(5), revision.quizId(), revision.ownerId(), 2, revision.title(), null,
                CREATED, revision.items().subList(0, 1), revision.sections().subList(0, 1));
        var lastUnclosed = new GlobalPolicy(baseFor(single, OVERALL_TIMING, true), true, FIVE_MINUTES, null, CLOSE_SECTION);
        var oneSection = resolver.resolveSections(new Request(1, single, single.id(), lastUnclosed, List.of()));
        assertThat(oneSection.sections()).hasSize(1);
        assertThat(oneSection.sections().get(0).duration()).isEqualTo(FIVE_MINUTES);
    }

    @Test
    void inheritsSettingsForSectionedRevisionsAndKeepsFlatResolutionIntact() {
        var flatPolicy = resolver.resolve(PolicyResolutionFixtures.request());
        var sectionOnly = new QuizRevision(id(2), revision.quizId(), revision.ownerId(), 2, revision.title(), null,
                CREATED, revision.items(), revision.sections());
        var global = new GlobalPolicy(baseFor(sectionOnly, NO_OVERALL_TIMER, false), false, null, null, CLOSE_SECTION);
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
        var flatGlobal = new GlobalPolicy(flatPolicy.policy(), false, null, null, CLOSE_SECTION);
        var result = resolver.resolveSections(new Request(1, flat, flat.id(), flatGlobal, List.of()));
        assertThat(result.global()).isEqualTo(flatGlobal);
        assertThat(result.sections()).isEmpty();
        assertThat(resolver.resolve(PolicyResolutionFixtures.request())).isEqualTo(flatPolicy);
        rejected(new Request(1, flat, flat.id(), flatGlobal, List.of(completeness(implicitId, true))), FORBIDDEN_OVERRIDE);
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
        var mixed = new GlobalPolicy(baseFor(revision, NO_OVERALL_TIMER, false), true, null,
                FIVE_MINUTES, CLOSE_SECTION);
        var result = resolve(mixed, new SectionOverride(section(1), TEN_MINUTES, null, null));
        assertThat(result.global().overallTiming()).isEqualTo(NO_OVERALL_TIMER);
        assertThat(result.sections().get(0).duration()).isNull();
        assertThat(result.sections().get(1).maximumBreakBeforeSection()).isEqualTo(FIVE_MINUTES);
        assertThat(result.sections().get(2).maximumBreakBeforeSection()).isNull();
        rejected(request(mixed, limitBreak(section(2), Duration.ofMinutes(1))), FORBIDDEN_OVERRIDE);

        var noSectionTimer = new GlobalPolicy(baseFor(revision, OVERALL_TIMING, false), false,
                null, null, CLOSE_SECTION);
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
        var contradictory = new GlobalPolicy(global.base(), false, null, FIVE_MINUTES, CLOSE_SECTION);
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
    void rejectsTimingAndCompletenessComposedForAnotherRevision() {
        var flat = new QuizRevision(id(99), revision.quizId(), revision.ownerId(), 1, revision.title(), null,
                CREATED, revision.items());
        var fourMinutes = new TimingPolicy(TimingMode.TOTAL_ATTEMPT, Duration.ofMinutes(4), null);
        var foreign = new GlobalPolicy(baseFor(flat, fourMinutes, true), true, FIFTEEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION);
        assertThat(foreign.overallTiming()).isEqualTo(fourMinutes);
        assertThat(foreign.requireAllAnswers()).isTrue();
        rejected(request(foreign, completeness(section(1), false)), SECTION_REVISION_MISMATCH);

        var sameRevision = global(true, FIVE_MINUTES, END_ATTEMPT);
        var resolved = resolve(sameRevision, completeness(section(1), false));
        assertThat(resolved.global().base().content().quizRevisionId()).isEqualTo(resolved.revisionId());
        assertThat(resolved.global().base().content().revisionSchemaVersion()).isEqualTo(resolved.revisionVersion());
        assertThat(resolved.global().overallTiming()).isEqualTo(OVERALL_TIMING);
        assertThat(resolved.global().requireAllAnswers()).isTrue();
        assertThat(resolved.sections().get(1).requireAllAnswersForSectionSubmission()).isFalse();
    }

    @Test
    void sectionBaseIsUsableForResolutionButNotForRuntimeCommandsOrSnapshots() {
        var base = baseFor(revision, NO_OVERALL_TIMER, false);
        assertThat(base.content()).isEqualTo(new ContentPolicy(revision.id(), 3, FormMode.PRECOMPUTED,
                SectionMode.EXPLICIT, CaseMode.REVISION_BOUND));
        var preset = BuiltInPracticePreset.REFERENCE;
        var normalRequest = new PolicyResolutionRequest(1, 1, "SHA-256", preset, base.content(), List.of());
        assertThatThrownBy(() -> resolver.resolve(normalRequest))
                .isInstanceOfSatisfying(PolicyResolutionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(UNSUPPORTED_SECTION_STRUCTURE));
        var format = new CanonicalPolicyFormat();
        assertThatThrownBy(() -> format.encode(preset, base, Map.of()))
                .isInstanceOfSatisfying(PolicyResolutionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(CANONICALIZATION_FAILED));
        var legacy = resolver.resolve(PolicyResolutionFixtures.request());
        var sectionJson = legacy.canonicalJson()
                .replace("\"revisionSchemaVersion\":1", "\"revisionSchemaVersion\":3")
                .replace("\"sections\":\"IMPLICIT_FLAT\"", "\"sections\":\"EXPLICIT\"")
                .replace("\"cases\":\"NOT_CONFIGURED\"", "\"cases\":\"REVISION_BOUND\"");
        var sectionHash = HexFormat.of().formatHex(CommandReceipt.sha256().digest(sectionJson.getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> format.decode(sectionJson, sectionHash))
                .isInstanceOfSatisfying(PolicySnapshotException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(PolicySnapshotException.Reason.UNSUPPORTED_VERSION));
        var created = new AttemptLifecycle.State(1, AttemptLifecycle.Execution.CREATED,
                AttemptLifecycle.AnswerCollection.NOT_STARTED);
        var sectionContext = new AttemptCommands.Context(AttemptCommands.Access.VERIFIED, base, created, 0, null, null);
        var flatContext = new AttemptCommands.Context(AttemptCommands.Access.VERIFIED, legacy.policy(), created, 0, null, null);
        var start = new AttemptCommands.Command(1, AttemptCommands.Type.START);
        var metadata = new AttemptCommands.Metadata(0, id(80), AttemptLifecycle.CommandIdentity.FRESH);
        assertThat(AttemptCommands.evaluate(start, sectionContext, metadata).reason())
                .isEqualTo(AttemptCommands.Reason.POLICY_FACTS_MISMATCH);
        assertThat(AttemptCommands.evaluate(start, flatContext, metadata).reason()).isEqualTo(AttemptCommands.Reason.ALLOWED);
    }

    @Test
    void countsBaseFailuresByReasonAndSuccessOnlyAfterCompletingResolution() {
        var preset = BuiltInPracticePreset.REFERENCE;
        var unsupported = new PresetReference(preset.id(), preset.version() + 1);
        assertThatThrownBy(() -> resolver.resolveSectionBase(revision, unsupported, List.of()))
                .isInstanceOfSatisfying(PresetResolutionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(PresetResolutionException.Reason.UNSUPPORTED_PRESET));
        assertThatThrownBy(() -> resolver.resolveSectionBase(null, preset, List.of()))
                .isInstanceOfSatisfying(PolicyResolutionException.class,
                        failure -> assertThat(failure.reason()).isEqualTo(INVALID_INPUT));
        var editable = new EditableResponsesChoice(false);
        var allowed = new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(editable));
        var editableWithoutDrafts = new SourceOverrides(OverrideSource.AUTHOR, 1, allowed,
                List.of(editable));
        assertThatThrownBy(() -> resolver.resolveSectionBase(revision, preset, List.of(editableWithoutDrafts)))
                .isInstanceOfSatisfying(PolicyValidationException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(PolicyValidationException.Reason.UNSUPPORTED_CAPABILITY));
        for (String reason : List.of("UNSUPPORTED_PRESET", "INVALID_INPUT", "UNSUPPORTED_CAPABILITY")) {
            assertThat(metrics.get("attempt.section.policy.resolutions").tag("version", "1")
                    .tag("outcome", "failure").tag("reason", reason).counter().count()).isEqualTo(1);
        }

        var base = resolver.resolveSectionBase(revision, preset, List.of());
        assertThat(metrics.find("attempt.section.policy.resolutions").tag("outcome", "success").counter()).isNull();
        resolve(new GlobalPolicy(base, false, null, null, CLOSE_SECTION));
        assertThat(metrics.get("attempt.section.policy.resolutions").tag("version", "1")
                .tag("outcome", "success").tag("reason", "none").counter().count()).isEqualTo(1);
    }

    @Test
    void rejectsDurationsThatCannotProduceASupportedDeadline() {
        var base = baseFor(revision, OVERALL_TIMING, false);
        var maximum = Duration.between(Instant.parse("1000-01-01T00:00:00Z"),
                Instant.parse("9999-12-31T23:59:59.999999Z"));
        var atLimit = new GlobalPolicy(base, true, maximum, maximum, CLOSE_SECTION);
        var result = resolve(atLimit, new SectionOverride(section(1), maximum, new LimitBreak(maximum), null));
        assertThat(result.sections().get(1).duration()).isEqualTo(maximum);
        assertThat(result.sections().get(1).maximumBreakBeforeSection()).isEqualTo(maximum);

        for (var invalid : List.of(maximum.plusNanos(1_000), Duration.ofSeconds(Long.MAX_VALUE))) {
            rejected(request(new GlobalPolicy(base, true, invalid, FIVE_MINUTES, CLOSE_SECTION)), INVALID_SECTION_DURATION);
            rejected(request(new GlobalPolicy(base, true, FIFTEEN_MINUTES, invalid, CLOSE_SECTION)), INVALID_BREAK_DURATION);
            rejected(request(atLimit, new SectionOverride(section(1), invalid, null, null)), INVALID_SECTION_DURATION);
            rejected(request(atLimit, limitBreak(section(1), invalid)), INVALID_BREAK_DURATION);
        }
    }

    @Test
    void streamsCanonicalHashesForLargeRevisionsWithAndWithoutBreaks() {
        int count = 8_000;
        var question = revision.items().get(0).question();
        var items = new ArrayList<QuizRevision.Item>(count);
        var sections = new ArrayList<RevisionSection>(count);
        for (int position = 0; position < count; position++) {
            var item = new QuizRevision.Item(id(10_000 + position), position, question);
            items.add(item);
            sections.add(new RevisionSection(id(20_000 + position), 1, position, "Section", null, List.of(item.id())));
        }
        var large = new QuizRevision(id(3), revision.quizId(), revision.ownerId(), 2, "Large exam", null, CREATED, items, sections);
        var base = baseFor(large, NO_OVERALL_TIMER, false);
        var noBreak = new GlobalPolicy(base, true, TEN_MINUTES, null, CLOSE_SECTION);
        var withBreak = new GlobalPolicy(base, true, TEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION);
        var breakRequest = new Request(1, large, large.id(), withBreak, List.of());
        var without = resolver.resolveSections(new Request(1, large, large.id(), noBreak, List.of()));
        var with = resolver.resolveSections(breakRequest);
        assertThat(without.sections()).hasSize(count);
        assertThat(with.sections()).hasSize(count);
        assertThat(with.sections().get(0).maximumBreakBeforeSection()).isNull();
        assertThat(with.sections().get(count - 1).maximumBreakBeforeSection()).isEqualTo(FIVE_MINUTES);
        assertThat(with.hash()).matches("[0-9a-f]{64}").isNotEqualTo(without.hash());
        assertThat(resolver.resolveSections(breakRequest).hash()).isEqualTo(with.hash());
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
    void restoresOnlyTheCanonicalHashForTheExactCapturedSectionTimer() {
        var global = global(false, FIVE_MINUTES, CLOSE_SECTION);
        var eightMinutes = resolve(global, new SectionOverride(section(1), Duration.ofMinutes(8), null, null));
        var twelveMinutes = resolve(global, new SectionOverride(section(1), Duration.ofMinutes(12), null, null));

        assertThat(eightMinutes.sections().get(1).duration()).isEqualTo(Duration.ofMinutes(8));
        assertThat(twelveMinutes.sections().get(1).duration()).isEqualTo(Duration.ofMinutes(12));
        assertThat(eightMinutes.hash()).isNotEqualTo(twelveMinutes.hash());
        for (var captured : List.of(eightMinutes, twelveMinutes)) {
            assertThat(SectionPolicyResolution.restore(captured.version(), captured.revisionId(), captured.revisionVersion(),
                    captured.global(), captured.sections(), captured.hash())).isEqualTo(captured);
        }

        assertThatThrownBy(() -> SectionPolicyResolution.restore(twelveMinutes.version(), twelveMinutes.revisionId(),
                twelveMinutes.revisionVersion(), twelveMinutes.global(), twelveMinutes.sections(), eightMinutes.hash()))
                .isInstanceOfSatisfying(PolicyResolutionException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(SECTION_POLICY_HASH_MISMATCH));
        assertThatThrownBy(() -> SectionPolicyResolution.restore(twelveMinutes.version(), twelveMinutes.revisionId(),
                twelveMinutes.revisionVersion(), twelveMinutes.global(), twelveMinutes.sections(), null))
                .isInstanceOfSatisfying(PolicyResolutionException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(SECTION_POLICY_HASH_MISMATCH));
        assertThatThrownBy(() -> SectionPolicyResolution.restore(2, twelveMinutes.revisionId(),
                twelveMinutes.revisionVersion(), twelveMinutes.global(), twelveMinutes.sections(), twelveMinutes.hash()))
                .isInstanceOfSatisfying(PolicyResolutionException.class, failure ->
                        assertThat(failure.reason()).isEqualTo(UNSUPPORTED_SECTION_POLICY_VERSION));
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
        var otherGlobal = new GlobalPolicy(baseFor(otherRevision, OVERALL_TIMING, false), true,
                FIFTEEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION);
        assertThat(result.hash()).isEqualTo("7b3184635fb6f72e59f415a6ee72c4926dd98adb226a3690a6ab79b92be5d6c4")
                .isNotEqualTo(
                resolver.resolveSections(new Request(1, otherRevision, otherRevision.id(), otherGlobal, List.of(a, b))).hash());
        assertThat(result.hash()).isNotEqualTo(resolve(global, a, limitBreak(section(1), Duration.ofMinutes(3))).hash());
        var laterTiming = new TimingPolicy(TimingMode.TOTAL_ATTEMPT, OVERALL_TIMING.duration(), OUTER_DEADLINE.plusSeconds(1));
        var laterDeadline = new GlobalPolicy(baseFor(revision, laterTiming, false), true,
                FIFTEEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION);
        assertThat(result.hash()).isNotEqualTo(resolve(laterDeadline, a, b).hash());
        var inherited = resolve(global);
        var explicit = resolve(global, completeness(section(0), false));
        assertThat(inherited.sections().get(0).requireAllAnswersForSectionSubmission()).isFalse();
        assertThat(explicit.sections().get(0).requireAllAnswersForSectionSubmission()).isFalse();
        assertThat(inherited.hash()).isNotEqualTo(explicit.hash());
    }

    private QuizRevision twoSectionExam() {
        return new QuizRevision(id(4), revision.quizId(), revision.ownerId(), 2, revision.title(), null,
                CREATED, revision.items().subList(0, 3), revision.sections().subList(0, 2));
    }

    private GlobalPolicy global(boolean requireAll, Duration maximumBreak, TimeoutScope scope) {
        return new GlobalPolicy(baseFor(revision, OVERALL_TIMING, requireAll), true,
                FIFTEEN_MINUTES, maximumBreak, scope);
    }

    private ResolvedAttemptPolicy baseFor(QuizRevision target, TimingPolicy timing, boolean requireAll) {
        return baseFor(target, timing, requireAll, requireAll);
    }

    private ResolvedAttemptPolicy baseFor(QuizRevision target, TimingPolicy timing, boolean editable, boolean requireAll) {
        var editing = new EditableResponsesChoice(requireAll);
        var allowed = new AllowedChoices(Set.of(), Set.of(), Set.of(true), Set.of(), Set.of(), Set.of(), Set.of(),
                Set.of(timing), Set.of(editing));
        var choices = new ArrayList<Choice>();
        choices.add(new TimingChoice(timing));
        if (editable) {
            choices.add(new DraftsChoice(true));
            choices.add(editing);
        }
        var overrides = List.of(new SourceOverrides(OverrideSource.AUTHOR, 1, allowed, choices));
        var preset = BuiltInPracticePreset.REFERENCE;
        if (target.flat()) {
            var content = new ContentPolicy(target.id(), target.schemaVersion(), FormMode.PRECOMPUTED,
                    SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
            return resolver.resolve(new PolicyResolutionRequest(1, 1, "SHA-256", preset, content, overrides)).policy();
        }
        return resolver.resolveSectionBase(target, preset, overrides);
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
