package uk.gegc.quizmaker.features.attempt.application.impl;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.application.AttemptStartService;
import uk.gegc.quizmaker.features.attempt.application.PracticeTranslationService;
import uk.gegc.quizmaker.features.attempt.application.PracticeTranslationService.GapReason;
import uk.gegc.quizmaker.features.attempt.domain.model.preset.BuiltInPracticePreset;
import uk.gegc.quizmaker.features.attempt.domain.model.selection.QuestionSelection;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeLanguageRepository;
import uk.gegc.quizmaker.features.attempt.infra.receipt.CanonicalCommandInput;
import uk.gegc.quizmaker.features.question.application.PublishedTranslationReader;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Status;
import uk.gegc.quizmaker.features.quiz.domain.model.revision.QuizRevision;
import uk.gegc.quizmaker.shared.validation.GenerationLanguagePolicy;

import static uk.gegc.quizmaker.features.attempt.domain.model.policy.ResolvedAttemptPolicy.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.preset.LegacyPracticeRequest.LaunchContext.ORDINARY;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.start.AttemptStartException.require;

@Component
public class PracticeLanguageCapture {
    private final PublishedTranslationReader translations;
    private final PracticeLanguageRepository repository;

    public PracticeLanguageCapture(PublishedTranslationReader translations, PracticeLanguageRepository repository) {
        this.translations = translations;
        this.repository = repository;
    }

    record Plan(PracticeTranslationService.Preview preview, List<PracticeLanguageRepository.Option> available) { }

    static void validateScope(AttemptStartService.Command command, PracticeTranslationService.Settings settings) {
        require(command != null && command.quizId() != null && command.content() != null
                && command.publicationVersion() > 0 && settings != null && settings.languages() != null
                && !settings.languages().isEmpty() && settings.languages().stream().allMatch(PracticeLanguageCapture::validCode),
                INVALID_INPUT);
        require(command.context() == ORDINARY && BuiltInPracticePreset.REFERENCE.equals(command.preset())
                && "ALL_AT_ONCE".equals(command.legacyMode())
                && command.content().formMode() == FormMode.PRECOMPUTED
                && command.delivery() == DeliveryMode.ALL_AT_ONCE
                && new NavigationPolicy(NavigationMode.FREE).equals(command.navigation())
                && QuestionSelection.Configuration.all().equals(command.selection())
                && new TimingPolicy(TimingMode.NONE).equals(command.timing()), UNSUPPORTED_CAPABILITY);
    }

    static boolean validCode(String language) {
        if (language == null) return false;
        try { return language.equals(GenerationLanguagePolicy.requireSupportedOrDefault(language)); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    Plan plan(QuizRevision revision, long publicationVersion, PracticeTranslationService.Settings settings) {
        require(revision.flat() && revision.scenarioGraph() == null && !revision.items().isEmpty()
                && revision.items().stream().noneMatch(item -> item.question().type() == QuestionType.HOTSPOT),
                UNSUPPORTED_CAPABILITY);
        var occurrences = revision.items().stream().collect(Collectors.groupingBy(item -> item.question().id()));
        var heads = new HashMap<String, Map<UUID, PublishedTranslationReader.Head>>();
        translations.latest(occurrences.keySet(), settings.languages()).forEach(head ->
                heads.computeIfAbsent(head.language(), language -> new HashMap<>()).put(head.questionRevisionId(), head));

        var token = JsonNodeFactory.instance.objectNode().put("revision", revision.id().toString())
                .put("publicationVersion", publicationVersion)
                .put("allowMixed", settings.allowMixed()).put("allowSwitch", settings.allowSwitch());
        var evidence = token.putObject("languages");
        var options = new ArrayList<PracticeTranslationService.Option>();
        var available = new ArrayList<PracticeLanguageRepository.Option>();
        var gaps = new ArrayList<PracticeTranslationService.Gap>();
        for (String language : settings.languages().stream().sorted().toList()) {
            var byRevision = heads.getOrDefault(language, Map.of());
            var languageEvidence = evidence.putObject(language);
            var questions = new ArrayList<PracticeLanguageRepository.Question>();
            int originals = 0;
            for (var revisionId : occurrences.keySet().stream().sorted().toList()) {
                var items = occurrences.get(revisionId);
                var type = items.get(0).question().type();
                var head = byRevision.get(revisionId);
                UUID translation = null;
                // For text-scored answers the original prompt and its answer key remain a pair.
                boolean originalRequired = type == QuestionType.OPEN || type == QuestionType.FILL_GAP;
                if (!originalRequired && head != null) {
                    languageEvidence.put(revisionId.toString(), head.versionId().toString());
                    if (head.status() == Status.COMPLETE) translation = head.versionId();
                }
                if (translation == null) {
                    originals += items.size();
                    var reason = originalRequired ? GapReason.ORIGINAL_ANSWER_REQUIRED
                            : head == null ? GapReason.ABSENT : GapReason.INCOMPLETE;
                    gaps.add(new PracticeTranslationService.Gap(language, revisionId,
                            head == null ? null : head.versionId(), reason, head == null ? List.of() : head.missingFields()));
                }
                questions.add(new PracticeLanguageRepository.Question(revisionId, translation));
            }
            boolean approved = originals == 0 || settings.allowMixed() && originals < revision.items().size();
            options.add(new PracticeTranslationService.Option(language, originals, approved));
            if (approved) available.add(new PracticeLanguageRepository.Option(language, originals != 0, questions));
        }
        return new Plan(new PracticeTranslationService.Preview(options, CanonicalCommandInput.fingerprint(1, token).digest(), gaps),
                List.copyOf(available));
    }

    void save(UUID attemptId, Plan plan, PracticeTranslationService.Selection selection) {
        repository.capture(attemptId, selection.settings().allowSwitch(), plan.available(), selection.language());
    }

    Plan verify(QuizRevision revision, long publicationVersion, PracticeTranslationService.Selection selection) {
        var plan = plan(revision, publicationVersion, selection.settings());
        require(plan.available().stream().anyMatch(option -> option.language().equals(selection.language())),
                LANGUAGE_UNAVAILABLE);
        require(plan.preview().fingerprint().equals(selection.previewFingerprint()), STALE_LANGUAGE_PREVIEW);
        return plan;
    }
}
