package uk.gegc.quizmaker.features.attempt.application;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import uk.gegc.quizmaker.features.attempt.domain.model.policy.AttemptLanguageSwitchPolicy;
import uk.gegc.quizmaker.features.question.domain.model.translation.QuestionTranslation.Key;

/** Internal language selection for the authenticated, flat, untimed practice boundary. */
public interface PracticeTranslationService {
    /** Author configuration from a trusted server caller. Switching defaults on for practice. */
    record Settings(Set<String> languages, boolean allowMixed, boolean allowSwitch) {
        public Settings {
            if (languages != null) languages = Set.copyOf(languages);
        }

        public Settings(Set<String> languages, boolean allowMixed) {
            this(languages, allowMixed, AttemptLanguageSwitchPolicy.PRACTICE.resolve(null));
        }
    }

    record Selection(Settings settings, String language, String previewFingerprint) { }

    record Option(String language, int originalQuestionCount, boolean available) { }

    enum GapReason { ABSENT, INCOMPLETE, ORIGINAL_ANSWER_REQUIRED }

    /** Internal diagnostic for the trusted caller. Use only aggregate warnings in participant output. */
    record Gap(String language, UUID questionRevisionId, UUID latestVersionId, GapReason reason, List<Key> missingFields) {
        public Gap { missingFields = List.copyOf(missingFields); }
    }

    /** Present mixed-language warnings before forwarding this fingerprint to start. */
    record Preview(List<Option> options, String fingerprint, List<Gap> gaps) {
        public Preview {
            options = List.copyOf(options);
            gaps = List.copyOf(gaps);
        }
    }

    record Switch(UUID attemptId, UUID commandId, long expectedLanguageVersion, String language) { }

    record Switched(String language, long languageVersion, boolean mixed, boolean replayed) { }

    Preview preview(AttemptStartService.Command start, Settings settings);

    Switched switchLanguage(Switch command);
}
