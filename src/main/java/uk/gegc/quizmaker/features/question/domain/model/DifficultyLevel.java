package uk.gegc.quizmaker.features.question.domain.model;

/** The numeric scale is independent of the legacy three-value projection. */
public record DifficultyLevel(String scaleVersion, int grade) {
    public static final String V1 = "difficulty-scale/v1";

    public DifficultyLevel {
        if (!V1.equals(scaleVersion) || grade < 1 || grade > 5) {
            throw new IllegalArgumentException("Unsupported difficulty scale or grade");
        }
    }

    public static DifficultyLevel fromLegacy(Difficulty value) {
        return new DifficultyLevel(V1, switch (value) {
            case EASY -> 2;
            case MEDIUM -> 3;
            case HARD -> 4;
        });
    }

    public static DifficultyLevel stored(Difficulty projection, String version, Integer grade) {
        if (version == null && grade == null) return null;
        if (grade == null) throw new IllegalArgumentException("Missing stored difficulty grade");
        var level = new DifficultyLevel(version, grade);
        if (level.legacyProjection() != projection) {
            throw new IllegalArgumentException("Stored difficulty projection does not match its grade");
        }
        return level;
    }

    public Difficulty legacyProjection() {
        return switch (grade) {
            case 1, 2 -> Difficulty.EASY;
            case 3 -> Difficulty.MEDIUM;
            case 4, 5 -> Difficulty.HARD;
            default -> throw new IllegalStateException("Invalid difficulty grade");
        };
    }

    public boolean conflictsWithLegacyEdit(Difficulty requested) {
        return requested != null && requested != legacyProjection() && (grade == 1 || grade == 5);
    }

    public String label() {
        return switch (grade) {
            case 1 -> "Very Easy";
            case 2 -> "Easy";
            case 3 -> "Medium";
            case 4 -> "Hard";
            case 5 -> "Very Hard";
            default -> throw new IllegalStateException("Invalid difficulty grade");
        };
    }
}
