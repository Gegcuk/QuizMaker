package uk.gegc.quizmaker.features.attempt.application.impl;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.attempt.api.dto.AttemptFormResponse;
import uk.gegc.quizmaker.features.attempt.api.dto.ParticipantAttemptView;
import uk.gegc.quizmaker.features.attempt.application.AttemptReadFactsService;
import uk.gegc.quizmaker.features.attempt.domain.model.form.AttemptDeliveryException;
import uk.gegc.quizmaker.features.attempt.domain.repository.PracticeLanguageRepository;
import uk.gegc.quizmaker.features.question.application.PublishedTranslationReader;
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

    record Localized(ParticipantAttemptView.PracticeLanguage language, List<ParticipantAttemptView.Item> items,
                     ParticipantResultView result) { }

    Localized apply(AttemptReadFactsService.Facts saved, List<ParticipantAttemptView.Item> items,
                    ParticipantResultView result) {
        if (items == null) return new Localized(null, null, result);
        var state = languages.state(saved.access().attemptId()).orElse(null);
        if (state == null) return new Localized(null, items, result);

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
        var visible = items.stream().map(item -> byItem.get(item.id())).collect(Collectors.toSet());
        if (visible.contains(null)) throw corrupt();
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
        var projected = items.stream().map(item -> {
            var binding = bindings.get(byItem.get(item.id()));
            if (binding.translationVersionId() == null) {
                if (!state.options().get(language)) throw corrupt();
                return new ParticipantAttemptView.Item(item.id(), item.position(), item.type(), item.questionText(),
                        item.content(), item.image(), true);
            }
            var translation = material.get(binding.translationVersionId());
            if (!translation.questionRevisionId().equals(binding.revisionId())
                    || !translation.version().language().equals(language)
                    || translation.version().material().status() != Status.COMPLETE) throw corrupt();
            var fields = texts.computeIfAbsent(binding.revisionId(), id -> translation.version().material().fields()
                    .stream().collect(Collectors.toMap(Field::key, Field::text)));
            return new ParticipantAttemptView.Item(item.id(), item.position(), item.type(),
                    required(fields, new Key(QUESTION_TEXT, null, null)), content(item.content(), fields), item.image(), null);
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
                    result.totalScore(), result.reviewAvailable(), localized);
        }
        return new Localized(choice, projected, result);
    }

    private static AttemptFormResponse.Content content(AttemptFormResponse.Content source, Map<Key, String> fields) {
        if (source instanceof AttemptFormResponse.Choices choices)
            return new AttemptFormResponse.Choices(options(choices.options(), fields));
        if (source instanceof AttemptFormResponse.Ordering ordering)
            return new AttemptFormResponse.Ordering(options(ordering.items(), fields));
        if (source instanceof AttemptFormResponse.Matching matching)
            return new AttemptFormResponse.Matching(matching.left().stream().map(option -> matching(option, fields)).toList(),
                    matching.right().stream().map(option -> matching(option, fields)).toList());
        if (source instanceof AttemptFormResponse.Compliance compliance)
            return new AttemptFormResponse.Compliance(compliance.statements().stream()
                    .map(option -> new AttemptFormResponse.ComplianceStatement(option.id(),
                            itemText(fields, option.id(), option.text()), option.image())).toList());
        if (source instanceof AttemptFormResponse.TrueFalse) return source;
        throw corrupt();
    }

    private static List<AttemptFormResponse.Option> options(List<AttemptFormResponse.Option> source, Map<Key, String> fields) {
        return source.stream().map(option -> new AttemptFormResponse.Option(option.id(),
                itemText(fields, option.id(), option.text()))).toList();
    }

    private static AttemptFormResponse.MatchingOption matching(AttemptFormResponse.MatchingOption option, Map<Key, String> fields) {
        return new AttemptFormResponse.MatchingOption(option.id(), itemText(fields, option.id(), option.text()), option.image());
    }

    private static String itemText(Map<Key, String> fields, UUID optionId, String source) {
        return source == null || source.isBlank() ? source : required(fields, new Key(ITEM_TEXT, optionId, null));
    }

    private static String required(Map<Key, String> fields, Key key) {
        var value = fields.get(key);
        if (value == null || value.isBlank()) throw corrupt();
        return value;
    }

    private static AttemptDeliveryException corrupt() {
        return new AttemptDeliveryException(AttemptDeliveryException.Reason.CORRUPT);
    }
}
