package uk.gegc.quizmaker.features.attempt.domain.model.policy;

/** Language-switch permission captured at start under Q85. */
public enum AttemptLanguageSwitchPolicy {
    PRACTICE(true),
    FORMAL_EXAM(false);

    private final boolean defaultEnabled;

    AttemptLanguageSwitchPolicy(boolean defaultEnabled) {
        this.defaultEnabled = defaultEnabled;
    }

    public boolean resolve(Boolean authorOverride) {
        return authorOverride == null ? defaultEnabled : authorOverride;
    }
}
