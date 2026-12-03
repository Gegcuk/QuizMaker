package uk.gegc.quizmaker.features.quiz.domain.model.revision;

import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** Immutable structure only: item identities, never question content, answers or case stimulus. */
public record RevisionSection(UUID id, int schemaVersion, int authoredPosition, String title,
                              String instructions, List<UUID> itemIds) {
    public static final int TITLE_CODE_POINTS = 100;
    public static final int INSTRUCTIONS_CODE_POINTS = 1_000;

    public RevisionSection {
        RevisionValues.version(schemaVersion);
        RevisionValues.require(id != null && authoredPosition >= 0);
        RevisionValues.require(validTitle(title) && validInstructions(instructions));
        RevisionValues.require(itemIds != null && itemIds.stream().allMatch(idValue -> idValue != null)
                && new HashSet<>(itemIds).size() == itemIds.size());
        itemIds = List.copyOf(itemIds);
    }

    public static boolean validTitle(String title) {
        return title != null && validText(title, TITLE_CODE_POINTS) && !title.isBlank();
    }

    public static boolean validInstructions(String instructions) {
        return instructions == null || validText(instructions, INSTRUCTIONS_CODE_POINTS);
    }

    private static boolean validText(String text, int maxCodePoints) {
        return text.length() <= 2 * maxCodePoints
                && text.codePointCount(0, text.length()) <= maxCodePoints
                && text.codePoints().noneMatch(point -> point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE);
    }

    @Override public String toString() {
        return "RevisionSection[version=" + schemaVersion + ",itemCount=" + itemIds.size() + "]";
    }
}
