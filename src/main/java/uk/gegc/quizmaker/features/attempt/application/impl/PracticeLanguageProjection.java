package uk.gegc.quizmaker.features.attempt.application.impl;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptView;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.model.form.ParticipantForm;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeLanguageRepository;
import uk.gegc.quizmaker.features.question.application.PublishedTranslationReader;
import uk.gegc.quizmaker.features.question.domain.model.contract.ParticipantContent;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.*;
import uk.gegc.quizmaker.features.result.api.dto.ParticipantResultView;

import static uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Kind.*;

@Component
public class PracticeLanguageProjection {
    private final PracticeLanguageRepository languages;
    private final PublishedTranslationReader translations;

    public PracticeLanguageProjection(PracticeLanguageRepository languages, PublishedTranslationReader translations) {
        this.languages = languages;
        this.translations = translations;
    }

    record Localized(ParticipantAttemptView.PracticeLanguage language, ParticipantForm form,
                     Set<UUID> originalItems, ParticipantResultView result, Map<UUID, Map<Key, String>> texts) {
        @Override public String toString() { return "Localized"; }
    }

    Localized apply(AttemptReadFactsService.Facts saved, ParticipantForm permitted, ParticipantResultView result) {
        var state = languages.state(saved.access().attemptId()).orElse(null);
        if (state == null) return new Localized(null, permitted, Set.of(), result, Map.of());

        var language = state.current().language();
        var choice = new ParticipantAttemptView.PracticeLanguage(language, state.current().version(),
                state.switchingEnabled() && saved.access().canCreateAttempt(),
                state.options().entrySet().stream().sorted(Map.Entry.comparingByKey())
                        .map(entry -> new ParticipantAttemptView.PracticeLanguageOption(entry.getKey(), entry.getValue()))
                        .toList());
        var revisions = saved.revision().items().stream().collect(Collectors.toMap(
                source -> source.id(), source -> source.question().id()));
        var byItem = saved.form().items().stream().collect(Collectors.toMap(
                item -> item.id(), item -> revisions.get(item.sourceItemId())));
        var visible = permitted.items().stream().map(item -> byItem.get(item.id())).collect(Collectors.toSet());
        if (visible.contains(null)) throw corrupt();
        var texts = captured(saved, state, visible);
        var originalItems = new HashSet<UUID>();
        var projected = permitted.items().stream().map(item -> {
            var fields = texts.get(byItem.get(item.id()));
            if (fields == null) {
                originalItems.add(item.id());
                return item;
            }
            return new ParticipantForm.Item(item.id(), item.position(), item.type(),
                    required(fields, new Key(QUESTION_TEXT, null, null)), content(item.content(), fields));
        }).toList();

        if (result != null && result.items() != null) {
            var localized = result.items().stream().map(item -> {
                var fields = texts.get(byItem.get(item.formItemId()));
                if (fields == null || item.explanation() == null) return item;
                return new ParticipantResultView.Item(item.formItemId(), item.score(), item.correctness(),
                        item.responseState(), item.submittedAnswer(), item.correctAnswer(),
                        required(fields, new Key(EXPLANATION, null, null)));
            }).toList();
            result = new ParticipantResultView(result.releaseVersion(), result.releasedAt(),
                    result.totalScore(), result.passed(), result.reviewAvailable(), localized);
        }
        return new Localized(choice, new ParticipantForm(permitted.id(), permitted.schemaVersion(), projected),
                Set.copyOf(originalItems), result, texts);
    }

    Map<UUID, Map<Key, String>> captured(AttemptReadFactsService.Facts saved, Set<UUID> visible) {
        return languages.state(saved.access().attemptId()).map(state -> captured(saved, state, visible)).orElseGet(Map::of);
    }

    private Map<UUID, Map<Key, String>> captured(AttemptReadFactsService.Facts saved,
            PracticeLanguageRepository.State state, Set<UUID> visible) {
        var language = state.current().language();
        var bindings = new HashMap<UUID, PracticeLanguageRepository.Question>();
        var ids = new HashSet<UUID>();
        for (var binding : languages.questions(saved.access().attemptId(), language, visible)) {
            if (bindings.putIfAbsent(binding.revisionId(), binding) != null) throw corrupt();
            if (binding.translationVersionId() != null) ids.add(binding.translationVersionId());
        }
        if (!bindings.keySet().equals(visible)) throw corrupt();

        var material = translations.captured(ids).stream().collect(Collectors.toMap(
                row -> row.version().id(), row -> row));
        if (!material.keySet().equals(ids)) throw corrupt();
        var texts = new HashMap<UUID, Map<Key, String>>();
        for (var binding : bindings.values()) {
            if (binding.translationVersionId() == null) {
                if (!Boolean.TRUE.equals(state.options().get(language))) throw corrupt();
                continue;
            }
            var translation = material.get(binding.translationVersionId());
            if (!translation.questionRevisionId().equals(binding.revisionId())
                    || !translation.version().language().equals(language)
                    || translation.version().material().status() != Status.COMPLETE) throw corrupt();
            texts.put(binding.revisionId(), translation.version().material().fields()
                    .stream().collect(Collectors.toMap(Field::key, Field::text)));
        }
        return texts;
    }

    private static ParticipantContent content(ParticipantContent source, Map<Key, String> fields) {
        if (source instanceof ParticipantContent.Choices choices)
            return new ParticipantContent.Choices(options(choices.options(), fields));
        if (source instanceof ParticipantContent.Ordering ordering)
            return new ParticipantContent.Ordering(options(ordering.items(), fields));
        if (source instanceof ParticipantContent.Matching matching)
            return new ParticipantContent.Matching(matching.left().stream().map(option -> matching(option, fields)).toList(),
                    matching.right().stream().map(option -> matching(option, fields)).toList());
        if (source instanceof ParticipantContent.Compliance compliance)
            return new ParticipantContent.Compliance(compliance.statements().stream()
                    .map(option -> new ParticipantContent.ComplianceStatement(option.id(),
                            itemText(fields, option.id(), option.text()), option.image())).toList());
        if (source instanceof ParticipantContent.TrueFalse) return source;
        throw corrupt();
    }

    private static List<ParticipantContent.Option> options(List<ParticipantContent.Option> source, Map<Key, String> fields) {
        return source.stream().map(option -> new ParticipantContent.Option(option.id(),
                itemText(fields, option.id(), option.text()))).toList();
    }

    private static ParticipantContent.MatchingOption matching(ParticipantContent.MatchingOption option, Map<Key, String> fields) {
        return new ParticipantContent.MatchingOption(option.id(), itemText(fields, option.id(), option.text()), option.image());
    }

    private static String itemText(Map<Key, String> fields, UUID optionId, String source) {
        return source == null || source.isBlank() ? source : required(fields, new Key(ITEM_TEXT, optionId, null));
    }

    static String required(Map<Key, String> fields, Key key) {
        var value = fields.get(key);
        if (value == null || value.isBlank()) throw corrupt();
        return value;
    }

    private static AttemptDeliveryException corrupt() {
        return new AttemptDeliveryException(AttemptDeliveryException.Reason.CORRUPT);
    }
}
