package uk.gegc.quizmaker.features.question.domain.model.contract;

public final class RubricValidationException extends IllegalArgumentException {
    private final Reason reason;

    public RubricValidationException(Reason reason) {
        super("Rubric contract rejected: " + reason.name() + " at " + reason.path());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        UNSUPPORTED_VERSION("version"),
        INVALID_UNIT("unit"),
        MISSING_RESPONSE_CONTRACT("response"),
        INVALID_CRITERION_COUNT("criteria"),
        INVALID_CRITERION_ID("criteria.id"),
        DUPLICATE_CRITERION_ID("criteria.id"),
        INVALID_WEIGHT("criteria.weightBasisPoints"),
        INVALID_TOTAL_WEIGHT("criteria.weightBasisPoints"),
        INVALID_LEVEL_COUNT("criteria.levels"),
        INVALID_LEVEL_ID("criteria.levels.id"),
        DUPLICATE_LEVEL_ID("criteria.levels.id"),
        INVALID_LEVEL_AWARD("criteria.levels.awardBasisPoints"),
        UNATTAINABLE_CRITERION_WEIGHT("criteria.levels.awardBasisPoints"),
        INVALID_BINDING("binding"),
        UNSUPPORTED_SCORING_VERSION("binding.scoring"),
        MISSING_RUBRIC("rubric"),
        UNEXPECTED_RUBRIC("rubric"),
        INCOMPATIBLE_RESPONSE_CONTRACT("binding.response"),
        INVALID_ENCODING("rubric");

        private final String path;

        Reason(String path) {
            this.path = path;
        }

        public String path() {
            return path;
        }
    }
}
