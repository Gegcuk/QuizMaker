package uk.gegc.quizmaker.features.ai.application;

/** A local observation about one field. Only a clear mismatch vetoes an item. */
@FunctionalInterface
public interface OutputLanguageDetector {
    enum Observation { MATCH, MISMATCH, INCONCLUSIVE, UNSUPPORTED, ERROR }

    Observation check(String text, String requestedLanguage);
}
