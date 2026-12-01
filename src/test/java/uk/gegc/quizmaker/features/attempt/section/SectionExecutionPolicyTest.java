package uk.gegc.quizmaker.features.attempt.section;

import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gegc.quizmaker.features.attempt.application.AttemptPolicyResolver;
import uk.gegc.quizmaker.features.attempt.application.SectionExecutionPolicyService.Settings;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPolicyResolverImpl;
import uk.gegc.quizmaker.features.attempt.application.impl.AttemptPresetServiceImpl;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.PolicyValidationException;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.receipt.CommandReceipt;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionException;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.PolicyResolutionRequest.*;
import uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.*;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException;
import uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.Reason;
import uk.gegc.quizmaker.features.attempt.infra.policy.SectionExecutionPolicyFormat;
import uk.gegc.quizmaker.features.question.domain.model.Difficulty;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuestionRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionCaseBlock;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.RevisionSection;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.AnswerChangeMode.EDIT_UNTIL_SECTION_SUBMISSION;
import static uk.gegc.quizmaker.features.attempt.domain.model.resolution.SectionPolicyResolution.TimeoutScope.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.ClockActivation.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.CompletionMode.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicy.VERSION;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionExecutionPolicyException.Reason.*;

class SectionExecutionPolicyTest {
    static final Instant NOW = Instant.parse("2026-12-01T12:00:00.123456Z");
    static final Duration FIVE_MINUTES = Duration.ofMinutes(5);
    static final Duration TEN_MINUTES = Duration.ofMinutes(10);
    static final Duration PRECISE_DURATION = TEN_MINUTES.plusNanos(1_000);
    private final AttemptPolicyResolver resolver = resolver();
    private final SectionExecutionPolicyFormat format = new SectionExecutionPolicyFormat();
    private final QuizRevision revision = revision(UUID.randomUUID(), UUID.randomUUID(), 2, true);

    @Test
    void sectionExpiryUsesCapturedScopeAndLastUnclosedFactAndDefersToOuterExpiry() {
        // SECTIONS-01/02
        var ordinary = roundTrip(settings(resolver, revision, TEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION));
        assertThat(ordinary.expiryOutcome(2, false)).isEqualTo(CLOSE_SECTION);
        assertThat(ordinary.expiryOutcome(1, false)).isEqualTo(END_ATTEMPT);
        assertThat(ordinary.expiryOutcome(2, true)).isEqualTo(END_ATTEMPT);
        var terminate = roundTrip(settings(resolver, revision, TEN_MINUTES, FIVE_MINUTES, END_ATTEMPT));
        assertThat(terminate.expiryOutcome(2, false)).isEqualTo(END_ATTEMPT);
        rejected(() -> ordinary.expiryOutcome(0, false), INVALID_INPUT);
    }

    @Test
    void boundedBreakNoBreakAndUntimedProgressionAreDistinctAndExposeOnlySafeMetadata() throws Exception {
        // SECTIONS-03/04/05
        UUID vocabulary = revision.sections().get(1).id();
        var timed = settings(resolver, revision, TEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION);
        var withBreak = roundTrip(timed).visibleSection(vocabulary);
        assertThat(withBreak.clockActivationAfterClosure()).isEqualTo(BOUNDED_BREAK);
        assertThat(withBreak.maximumIncomingBreak()).isEqualTo(FIVE_MINUTES);
        assertThat(withBreak.duration()).isEqualTo(TEN_MINUTES);
        var immediate = new Settings(VERSION, timed.global(), SUBMIT_SECTION,
                List.of(new SectionOverride(vocabulary, PRECISE_DURATION, new DisableBreak(), null)));
        var withoutBreak = roundTrip(immediate).visibleSection(vocabulary);
        assertThat(withoutBreak.clockActivationAfterClosure()).isEqualTo(AT_PREVIOUS_CLOSURE);
        assertThat(withoutBreak.maximumIncomingBreak()).isNull();
        assertThat(withoutBreak.duration()).isEqualTo(PRECISE_DURATION);
        var untimed = roundTrip(settings(resolver, revision, null, null, CLOSE_SECTION)).visibleSection(vocabulary);
        assertThat(untimed.clockActivationAfterClosure()).isEqualTo(PARTICIPANT_DRIVEN_UNTIMED);
        assertThat(untimed.duration()).isNull();
        assertThat(untimed.maximumIncomingBreak()).isNull();
        var mapper = JsonMapper.builder().addModule(new JavaTimeModule()).build();
        var fieldNames = mapper.readTree(mapper.writeValueAsString(untimed)).fieldNames();
        var fields = new ArrayList<String>();
        fieldNames.forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder("sectionId", "duration", "maximumIncomingBreak",
                "requireAllAnswersForVoluntarySubmission");
    }

    @Test
    void attemptFinalizationRequiresGroupingAndCannotBeCombinedWithExplicitSectionSubmission() {
        // SECTIONS-06
        UUID grammar = revision.sections().get(0).id();
        UUID vocabulary = revision.sections().get(1).id();
        var global = editableGrouping(resolver, revision).global();
        var restored = roundTrip(new Settings(VERSION, global, GROUPING_ONLY, List.of()));
        assertThat(restored.completionMode()).isEqualTo(GROUPING_ONLY);
        assertThat(restored.visibleSection(grammar).requireAllAnswersForVoluntarySubmission()).isFalse();
        assertThat(restored.visibleSection(vocabulary).requireAllAnswersForVoluntarySubmission()).isFalse();
        assertThat(restored.requiresAnswersForAttemptSubmission(false)).isTrue();
        assertThat(restored.requiresAnswersForAttemptSubmission(true)).isFalse();
        assertThat(restored.resolution().global().base().disclosure().releaseOf(DisclosureCategory.CORRECT_ANSWER))
                .isEqualTo(ReleaseMoment.AFTER_COMPLETION);
        assertThat(restored.resolution().global().base().answerChange().mode()).isEqualTo(AnswerChangeMode.EDIT_UNTIL_FINALIZATION);

        var explicitCompleteness = List.of(new SectionOverride(grammar, null, null, false));
        rejected(() -> resolve(new Settings(VERSION, global, SUBMIT_SECTION, List.of())), INVALID_POLICY);
        rejected(() -> resolve(new Settings(VERSION, global, SUBMIT_SECTION, explicitCompleteness)), INVALID_POLICY);
        rejected(() -> resolve(new Settings(VERSION, global, GROUPING_ONLY, explicitCompleteness)), INVALID_POLICY);

        String invalidStored = format.encode(restored).canonical().replace("\"GROUPING_ONLY\"", "\"SUBMIT_SECTION\"");
        rejected(() -> format.decode(VERSION, invalidStored, digest(invalidStored)), CORRUPT_POLICY);
    }

    @Test
    void sectionSubmissionRetainsTheExplicitCompletenessOverridesAndHashesItsBoundary() {
        UUID grammar = revision.sections().get(0).id();
        UUID vocabulary = revision.sections().get(1).id();
        var ordinary = settings(resolver, revision, null, null, CLOSE_SECTION);
        var submitted = roundTrip(new Settings(VERSION, ordinary.global(), SUBMIT_SECTION,
                List.of(new SectionOverride(grammar, null, null, true),
                        new SectionOverride(vocabulary, null, null, false))));
        assertThat(submitted.completionMode()).isEqualTo(SUBMIT_SECTION);
        assertThat(submitted.visibleSection(grammar).requireAllAnswersForVoluntarySubmission()).isTrue();
        assertThat(submitted.visibleSection(vocabulary).requireAllAnswersForVoluntarySubmission()).isFalse();
        var grouping = new Settings(VERSION, ordinary.global(), GROUPING_ONLY, List.of());
        assertThat(format.commandHash(revision.id(), grouping)).isNotEqualTo(format.commandHash(revision.id(), ordinary));
        assertThat(format.encode(roundTrip(grouping)).hash()).isNotEqualTo(format.encode(roundTrip(ordinary)).hash());
    }

    @Test
    void sectionEditablePolicyRetainsItsBoundaryAndProtectedDisclosureOnRestore() {
        var editable = editableSubmission(resolver, revision);
        var saved = roundTrip(editable);
        var base = saved.resolution().global().base();
        assertThat(base.answerChange().mode()).isEqualTo(EDIT_UNTIL_SECTION_SUBMISSION);
        assertThat(base.submission().draftsEnabled()).isTrue();
        assertThat(base.disclosure().rules()).noneMatch(rule -> rule.when() == ReleaseMoment.AFTER_ACCEPTANCE);
        assertThat(base.disclosure().releaseOf(DisclosureCategory.CORRECT_ANSWER)).isEqualTo(ReleaseMoment.AFTER_COMPLETION);
        assertThat(saved.completionMode()).isEqualTo(SUBMIT_SECTION);
        assertThat(saved.visibleSection(revision.sections().get(0).id()).requireAllAnswersForVoluntarySubmission()).isFalse();
        assertThat(saved.visibleSection(revision.sections().get(1).id()).requireAllAnswersForVoluntarySubmission()).isTrue();

        rejected(() -> resolve(new Settings(VERSION, editable.global(), GROUPING_ONLY, List.of())), INVALID_POLICY);
        String corrupt = format.encode(saved).canonical().replace("\"SUBMIT_SECTION\"", "\"GROUPING_ONLY\"");
        rejected(() -> format.decode(VERSION, corrupt, digest(corrupt)), CORRUPT_POLICY);
    }

    @Test
    void sectionEditingRequiresStructuredContentAndAnExplicitAuthorChoice() {
        var flat = revision(UUID.randomUUID(), UUID.randomUUID(), 0, false);
        var flatContent = new ContentPolicy(flat.id(), 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED);
        var author = editableChoices(OverrideSource.AUTHOR, EDIT_UNTIL_SECTION_SUBMISSION);
        var request = new PolicyResolutionRequest(1, 1, "SHA-256", BuiltInPracticePreset.REFERENCE,
                flatContent, List.of(author));
        assertThatThrownBy(() -> resolver.resolve(request)).isInstanceOfSatisfying(PolicyValidationException.class,
                failure -> assertThat(failure.reason()).isEqualTo(PolicyValidationException.Reason.UNSUPPORTED_CAPABILITY));

        var participant = new SourceOverrides(OverrideSource.PARTICIPANT, 1, author.allowed(),
                List.of(new EditableResponsesChoice(true, EDIT_UNTIL_SECTION_SUBMISSION)));
        assertThatThrownBy(() -> resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE,
                List.of(author, participant))).isInstanceOfSatisfying(PolicyResolutionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(PolicyResolutionException.Reason.FORBIDDEN_OVERRIDE));
    }

    @ParameterizedTest
    @EnumSource(value = AnswerChangeMode.class, names = {"EDIT_UNTIL_FINALIZATION", "EDIT_UNTIL_SECTION_SUBMISSION"})
    void authorGrantAllowsOnlyTheExactEditingBoundaryEvenWithTheSameCompleteness(AnswerChangeMode allowedMode) {
        var granted = editableChoices(OverrideSource.AUTHOR, allowedMode);
        var authorized = resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE, List.of(granted));
        assertThat(authorized.answerChange().mode()).isEqualTo(allowedMode);
        assertThat(authorized.submission().requireAllAnswers()).isTrue();

        var otherMode = allowedMode == EDIT_UNTIL_SECTION_SUBMISSION
                ? AnswerChangeMode.EDIT_UNTIL_FINALIZATION : EDIT_UNTIL_SECTION_SUBMISSION;
        var ungranted = new SourceOverrides(OverrideSource.AUTHOR, 1, granted.allowed(),
                List.of(new DraftsChoice(true), new EditableResponsesChoice(true, otherMode)));
        assertThatThrownBy(() -> resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE,
                List.of(ungranted))).isInstanceOfSatisfying(PolicyResolutionException.class,
                failure -> assertThat(failure.reason()).isEqualTo(PolicyResolutionException.Reason.FORBIDDEN_OVERRIDE));
    }

    @Test
    void digestBindsNavigationAndRejectsMalformedAndUnknownEvidence() {
        var ordinary = settings(resolver, revision, TEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION);
        var first = roundTrip(ordinary);
        var navigation = new NavigationPolicy(NavigationMode.SEQUENTIAL, new NavigationRules(1, false, false));
        var allowed = new AllowedChoices(Set.of(), Set.of(), Set.of(), Set.of(navigation));
        var authored = new SourceOverrides(OverrideSource.AUTHOR, 1, allowed, List.of(new NavigationChoice(navigation)));
        var base = resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE, List.of(authored));
        var second = roundTrip(new Settings(VERSION,
                new GlobalPolicy(base, true, TEN_MINUTES, FIVE_MINUTES, CLOSE_SECTION), SUBMIT_SECTION, List.of()));
        assertThat(first.resolution().hash()).isEqualTo(second.resolution().hash());
        var encoded = format.encode(first);
        assertThat(format.encode(second).hash()).isNotEqualTo(encoded.hash());
        assertThat(second.resolution().global().base().navigation()).isEqualTo(navigation);
        rejected(() -> format.decode(VERSION + 1, encoded.canonical(), encoded.hash()), UNSUPPORTED_VERSION);
        String preliminary = encoded.canonical().replace("\"completionMode\":\"SUBMIT_SECTION\",", "")
                .replace("\"version\":2", "\"version\":1");
        rejected(() -> format.decode(1, preliminary, digest(preliminary)), UNSUPPORTED_VERSION);
        String future = encoded.canonical().replace("\"resolutionVersion\":1", "\"resolutionVersion\":2");
        assertThat(future).isNotEqualTo(encoded.canonical());
        rejected(() -> format.decode(VERSION, future, digest(future)), UNSUPPORTED_VERSION);
        String duplicate = encoded.canonical().replace("\"resolutionVersion\":1", "\"resolutionVersion\":1,\"resolutionVersion\":1");
        rejected(() -> format.decode(VERSION, duplicate, digest(duplicate)), CORRUPT_POLICY);
        rejected(() -> format.decode(VERSION, preliminary, digest(preliminary)), CORRUPT_POLICY);
        rejected(() -> format.decode(VERSION, encoded.canonical() + " ", encoded.hash()), CORRUPT_POLICY);
    }

    @Test
    void implicitFlatPreviewPreservesOriginalPolicyWithoutExplicitSections() {
        var flat = revision(UUID.randomUUID(), UUID.randomUUID(), 0, false);
        var settings = settings(resolver, flat, null, null, CLOSE_SECTION);
        var resolution = resolver.resolveSections(new Request(1, flat, flat.id(), settings.global(), List.of()));
        var policy = new SectionExecutionPolicy(resolution, GROUPING_ONLY);
        assertThat(policy.implicitFlat()).isTrue();
        assertThat(policy.orderedSectionIds()).isEmpty();
        assertThat(policy.resolution().global().base()).isEqualTo(settings.global().base());
        rejected(() -> policy.visibleSection(UUID.randomUUID()), NOT_FOUND);
    }

    private SectionExecutionPolicy resolve(Settings settings) {
        var resolution = resolver.resolveSections(new Request(1, revision, revision.id(), settings.global(), settings.overrides()));
        return new SectionExecutionPolicy(resolution, settings.completionMode());
    }

    private SectionExecutionPolicy roundTrip(Settings settings) {
        var policy = resolve(settings);
        var encoded = format.encode(policy);
        var restored = new SectionExecutionPolicyFormat().decode(VERSION, encoded.canonical(), encoded.hash());
        assertThat(restored).isEqualTo(policy);
        assertThat(format.encode(restored)).isEqualTo(encoded);
        return restored;
    }

    static void rejected(Runnable call, Reason reason) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(SectionExecutionPolicyException.class, failure -> {
            assertThat(failure.reason()).isEqualTo(reason);
            assertThat(failure).hasNoCause();
        });
    }

    static AttemptPolicyResolver resolver() {
        return new AttemptPolicyResolverImpl(new AttemptPresetServiceImpl(), new SimpleMeterRegistry());
    }

    static Settings editableGrouping(AttemptPolicyResolver resolver, QuizRevision revision) {
        var authored = editableChoices(OverrideSource.AUTHOR, AnswerChangeMode.EDIT_UNTIL_FINALIZATION);
        var base = resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE, List.of(authored));
        return new Settings(VERSION, new GlobalPolicy(base, false, null, null, CLOSE_SECTION), GROUPING_ONLY, List.of());
    }

    static Settings editableSubmission(AttemptPolicyResolver resolver, QuizRevision revision) {
        var authored = editableChoices(OverrideSource.AUTHOR, EDIT_UNTIL_SECTION_SUBMISSION);
        var base = resolver.resolveSectionBase(revision, BuiltInPracticePreset.REFERENCE, List.of(authored));
        var grammar = new SectionOverride(revision.sections().get(0).id(), null, null, false);
        return new Settings(VERSION, new GlobalPolicy(base, false, null, null, CLOSE_SECTION), SUBMIT_SECTION, List.of(grammar));
    }

    private static SourceOverrides editableChoices(OverrideSource source, AnswerChangeMode mode) {
        var choice = new EditableResponsesChoice(true, mode);
        var allowed = new AllowedChoices(Set.of(), Set.of(), Set.of(true), Set.of(), Set.of(), Set.of(),
                Set.of(), Set.of(), Set.of(choice));
        return new SourceOverrides(source, 1, allowed, List.of(new DraftsChoice(true), choice));
    }

    static Settings settings(AttemptPolicyResolver resolver, QuizRevision revision, Duration duration,
                             Duration maximumBreak, TimeoutScope scope) {
        var preset = BuiltInPracticePreset.REFERENCE;
        var base = revision.flat()
                ? resolver.resolve(new PolicyResolutionRequest(1, 1, "SHA-256", preset, new ContentPolicy(
                        revision.id(), 1, FormMode.PRECOMPUTED, SectionMode.IMPLICIT_FLAT, CaseMode.NOT_CONFIGURED), List.of())).policy()
                : resolver.resolveSectionBase(revision, preset, List.of());
        return new Settings(VERSION, new GlobalPolicy(base, duration != null, duration, maximumBreak, scope),
                revision.flat() ? GROUPING_ONLY : SUBMIT_SECTION, List.of());
    }

    static QuizRevision revision(UUID quiz, UUID owner, int sectionCount, boolean withCase) {
        var question = new QuestionRevision(UUID.randomUUID(), UUID.randomUUID(), 1, QuestionType.MCQ_SINGLE,
                Difficulty.EASY, "Fixture question", """
                {"options":[{"id":"a","text":"Protected alpha","correct":true},{"id":"b","text":"Beta","correct":false}]}
                """, "Protected hint", "Protected explanation", null, null, NOW,
                List.of(new QuestionRevision.Option(UUID.randomUUID(), "a", 0),
                        new QuestionRevision.Option(UUID.randomUUID(), "b", 1)));
        var items = new ArrayList<QuizRevision.Item>();
        for (int position = 0; position < Math.max(2, sectionCount * 2); position++) {
            items.add(new QuizRevision.Item(UUID.randomUUID(), position, question));
        }
        UUID revision = UUID.randomUUID();
        if (sectionCount == 0) return new QuizRevision(revision, quiz, owner, 1, "Languages", null, NOW, items);
        var sections = new ArrayList<RevisionSection>();
        for (int section = 0; section < sectionCount; section++) {
            sections.add(new RevisionSection(UUID.randomUUID(), 1, section * 3, "Section " + section, "Author stimulus",
                    items.subList(section * 2, section * 2 + 2).stream().map(QuizRevision.Item::id).toList()));
        }
        var cases = withCase ? List.of(new RevisionCaseBlock(UUID.randomUUID(), 1, sections.get(1).id(), 5,
                UUID.randomUUID(), true, sections.get(1).itemIds())) : List.<RevisionCaseBlock>of();
        return new QuizRevision(revision, quiz, owner, withCase ? 3 : 2, "Languages", null, NOW, items, sections, cases);
    }

    private static String digest(String value) {
        return HexFormat.of().formatHex(CommandReceipt.sha256().digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
