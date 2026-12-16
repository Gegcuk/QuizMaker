package uk.gegc.quizmaker.features.ai.application;

import uk.gegc.quizmaker.features.question.domain.model.Question;
import uk.gegc.quizmaker.features.question.domain.model.QuestionType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** Keeps validated attempts until the job can compare them in source order, including at the deadline. */
public final class ChunkGenerationBuffer {
    private static final ThreadLocal<ChunkGenerationBuffer> SUBMISSION = new ThreadLocal<>();
    // Each invocation is bounded by the existing provider budget. Keep the original type and attempt order.
    private final Map<QuestionType, List<List<Question>>> attempts = new LinkedHashMap<>();
    private final Set<GeneratedQuestionSemanticIdentity.Identity> alreadyAccepted;
    private boolean frozen;
    private List<Question> completed;

    public ChunkGenerationBuffer() {
        this(Set.of());
    }

    /** Redistribution updates the job's accepted set only after freezing this buffer. */
    public ChunkGenerationBuffer(Set<GeneratedQuestionSemanticIdentity.Identity> alreadyAccepted) {
        this.alreadyAccepted = alreadyAccepted;
    }

    public static ChunkGenerationBuffer currentSubmission() {
        return SUBMISSION.get();
    }

    public <T> T submit(Supplier<T> action) {
        ChunkGenerationBuffer previous = SUBMISSION.get();
        SUBMISSION.set(this);
        try {
            return action.get();
        } finally {
            if (previous == null) SUBMISSION.remove(); else SUBMISSION.set(previous);
        }
    }

    public synchronized void record(QuestionType type, List<Question> questions) {
        if (frozen || questions.isEmpty() || ProviderDeadline.isExpired()) return;
        attempts.computeIfAbsent(type, ignored -> new ArrayList<>()).add(List.copyOf(questions));
    }

    public synchronized List<Question> bestFor(QuestionType type) {
        return bestAttempt(attempts.getOrDefault(type, List.of()), alreadyAccepted);
    }

    private static List<Question> bestAttempt(List<List<Question>> choices,
                                              Set<GeneratedQuestionSemanticIdentity.Identity> seen) {
        if (choices.isEmpty()) return List.of();
        if (choices.size() == 1) return choices.get(0);
        List<Question> best = List.of();
        long mostNew = -1;
        for (List<Question> choice : choices) {
            long added = choice.stream()
                    .map(GeneratedQuestionSemanticIdentity::from)
                    .flatMap(Optional::stream)
                    .filter(identity -> !seen.contains(identity))
                    .distinct()
                    .count();
            // Keep the earliest attempt on ties, including when all items are duplicates.
            if (added > mostNew) {
                mostNew = added;
                best = choice;
            }
        }
        return best;
    }

    public synchronized void complete(List<Question> questions) {
        if (!frozen && !ProviderDeadline.isExpired()) completed = List.copyOf(questions);
    }

    public synchronized List<Question> freeze() {
        frozen = true;
        if (completed != null) return new ArrayList<>(completed);
        return selectAgainst(alreadyAccepted);
    }

    synchronized boolean hasAlternatives() {
        return attempts.values().stream().anyMatch(choices -> choices.size() > 1);
    }

    /** A completed chunk's local winner is provisional until earlier source indexes have been reconciled. */
    synchronized List<Question> selectAgainst(Set<GeneratedQuestionSemanticIdentity.Identity> seen) {
        if (!frozen) throw new IllegalStateException("Freeze the chunk before selecting attempts");
        List<Question> result = new ArrayList<>();
        for (var choices : attempts.values()) {
            result.addAll(bestAttempt(choices, seen));
        }
        return result;
    }
}
