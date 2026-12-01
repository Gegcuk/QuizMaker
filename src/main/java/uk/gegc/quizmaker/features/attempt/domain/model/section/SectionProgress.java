package uk.gegc.quizmaker.features.attempt.domain.model.section;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.Reason.*;
import static uk.gegc.quizmaker.features.attempt.domain.model.section.SectionCommandException.require;

/** Ordered section progression over the selected, immutable form; section IDs are not authorization. */
public record SectionProgress(long version, int closedCount, Phase phase) {
    public enum Phase { ACTIVE, WAITING, COMPLETE, TERMINAL_REQUIRED }
    public enum Transition { SUBMITTED, OPENED, EXPIRED, TERMINAL_DUE }

    public static SectionProgress initial() {
        return new SectionProgress(0, 0, Phase.ACTIVE);
    }

    public static SectionProgress restore(Step step, List<UUID> orderedSections) {
        int count = step.progress().closedCount();
        var phase = step.progress().phase();
        int affected = switch (step.transition()) {
            case OPENED -> count;
            case TERMINAL_DUE -> Math.min(count, orderedSections.size() - 1);
            case SUBMITTED, EXPIRED -> count - 1;
        };
        require(count >= 0 && count <= orderedSections.size() && affected >= 0
                && affected < orderedSections.size() && orderedSections.get(affected).equals(step.sectionId()), CORRUPT);
        require(switch (step.transition()) {
            case OPENED -> count > 0 && phase == Phase.ACTIVE;
            case SUBMITTED -> phase == (count == orderedSections.size() ? Phase.COMPLETE : Phase.WAITING);
            case EXPIRED -> phase == (count == orderedSections.size() ? Phase.TERMINAL_REQUIRED : Phase.WAITING);
            case TERMINAL_DUE -> phase == Phase.TERMINAL_REQUIRED;
        }, CORRUPT);
        require(step.progress().version() > 0 && step.progress().version() >= count
                && step.progress().version() <= 2L * count + 1, CORRUPT);
        return step.progress();
    }

    public UUID activeSection(List<UUID> orderedSections) {
        return phase == Phase.ACTIVE ? orderedSections.get(closedCount) : null;
    }

    public void requireActive(UUID section, List<UUID> orderedSections) {
        require(section != null && section.equals(activeSection(orderedSections)), NOT_FOUND);
    }

    public SectionProgress close(int sectionCount, boolean expired) {
        require((phase == Phase.ACTIVE || expired && phase == Phase.WAITING) && closedCount < sectionCount, INACTIVE);
        var next = closedCount + 1;
        return new SectionProgress(version + 1, next, next < sectionCount ? Phase.WAITING
                : expired ? Phase.TERMINAL_REQUIRED : Phase.COMPLETE);
    }

    public SectionProgress open() {
        require(phase == Phase.WAITING, INACTIVE);
        return new SectionProgress(version + 1, closedCount, Phase.ACTIVE);
    }

    public SectionProgress terminalDue() {
        require(phase == Phase.ACTIVE || phase == Phase.WAITING || phase == Phase.COMPLETE, INACTIVE);
        return new SectionProgress(version + 1, closedCount, Phase.TERMINAL_REQUIRED);
    }

    public record Step(UUID commandId, UUID attemptId, UUID formId, UUID sectionId, Transition transition,
                       SectionProgress progress, Instant effectiveAt) {}
}
