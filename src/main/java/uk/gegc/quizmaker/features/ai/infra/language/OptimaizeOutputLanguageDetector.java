package uk.gegc.quizmaker.features.ai.infra.language;

import com.optimaize.langdetect.LanguageDetector;
import com.optimaize.langdetect.LanguageDetectorBuilder;
import com.optimaize.langdetect.ngram.NgramExtractors;
import com.optimaize.langdetect.profiles.LanguageProfileReader;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import uk.gegc.quizmaker.features.ai.application.OutputLanguageDetector;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public final class OptimaizeOutputLanguageDetector implements OutputLanguageDetector {
    private static final Pattern WORD = Pattern.compile("\\p{L}+");
    private static final int MAX_SAMPLE = 2_000;

    // Share the read-only profiles across concurrent workers. A missing profile resource must
    // not prevent application startup or turn an accepted job into a provider retry.
    private record Model(LanguageDetector detector, Set<String> languages) {
        private static final Model INSTANCE = load();

        private static Model load() {
            try {
                var profiles = new LanguageProfileReader().readAllBuiltIn();
                var languages = profiles.stream().map(profile -> profile.getLocale().getLanguage())
                        .collect(Collectors.toUnmodifiableSet());
                return new Model(LanguageDetectorBuilder.create(NgramExtractors.standard())
                        .seed(0).withProfiles(profiles).build(), languages);
            } catch (IOException | RuntimeException failure) {
                return new Model(null, Set.of());
            }
        }
    }

    @Override
    public Observation check(String text, String requestedLanguage) {
        Model model = Model.INSTANCE;
        if (model.detector() == null) return Observation.ERROR;
        if (!model.languages().contains(requestedLanguage)) return Observation.UNSUPPORTED;
        // Optimaize's trace output includes individual n-grams. Never pass it private text in that mode.
        if (LoggerFactory.getLogger(model.detector().getClass()).isTraceEnabled()) return Observation.ERROR;

        String sample = text.substring(0, Math.min(text.length(), MAX_SAMPLE));
        var words = WORD.matcher(sample);
        int letters = 0;
        int tokens = 0;
        int capitalized = 0;
        while (words.find()) {
            tokens++;
            letters += words.end() - words.start();
            if (Character.isUpperCase(sample.codePointAt(words.start()))) capitalized++;
        }
        // Retain names, acronyms, numbers and short fragments. Scripts without word spaces
        // can still supply a substantial sample in a single run.
        boolean continuous = sample.codePoints().anyMatch(Character::isIdeographic);
        if (letters < 12 || (!continuous && (tokens < 3 || capitalized * 2 > tokens))) {
            return Observation.INCONCLUSIVE;
        }
        var candidates = model.detector().getProbabilities(sample);
        if (candidates.isEmpty() || candidates.get(0).getProbability() < 0.99) return Observation.INCONCLUSIVE;
        String detected = candidates.get(0).getLocale().getLanguage();
        if (detected.equals(requestedLanguage)) return Observation.MATCH;
        var scripts = sample.codePoints().filter(Character::isLetter).mapToObj(Character.UnicodeScript::of)
                .distinct().limit(2).toList();
        if (scripts.size() != 1) return Observation.INCONCLUSIVE;
        // Very short same-script captions can receive a near-certain but incorrect prediction.
        // Require corroborating script evidence for them, e.g. Latin prose requested in Russian.
        if (tokens < 6 || letters < 30) {
            Locale target = Locale.forLanguageTag(requestedLanguage);
            String nativeName = target.getDisplayLanguage(target);
            if (nativeName.equals(requestedLanguage) || nativeName.codePoints().filter(Character::isLetter)
                    .anyMatch(cp -> Character.UnicodeScript.of(cp) == scripts.get(0))) {
                return Observation.INCONCLUSIVE;
            }
        }
        return Observation.MISMATCH;
    }
}
